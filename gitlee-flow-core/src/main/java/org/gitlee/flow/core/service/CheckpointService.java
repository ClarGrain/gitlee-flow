package org.gitlee.flow.core.service;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.gitlee.flow.core.repository.ExecutionCheckpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.alibaba.fastjson2.JSON;

/**
 * 断点续爬 checkpoint 落库：执行失败/被停止时保存快照（变量、已完成节点、循环进度、
 * 失败节点、失败归因、页面快照）。落库失败只告警，不影响流程执行结果。
 */
@Service
public class CheckpointService {

	private static final Logger log = LoggerFactory.getLogger(CheckpointService.class);

	/** 续跑租约时长（毫秒）；长续跑靠 renewLease 心跳续期，见 Gitlee.resumeCheckpoint */
	public static final long LEASE_MS = 30 * 60 * 1000L;

	private final ExecutionCheckpointRepository repository;

	public CheckpointService(ExecutionCheckpointRepository repository) {
		this.repository = repository;
	}

	/**
	 * 从执行上下文保存 checkpoint。失败节点优先取首个失败点，被停止（无失败点）取最近节点。
	 * 无可续跑节点或无流程 XML 时不保存，返回 null。
	 */
	@Transactional
	public String save(String executionId, String flowId, String flowName, String flowXml,
			GitleeContext context, String errorMessage) {
		if (executionId == null || StringUtils.isBlank(flowXml) || context == null) {
			return null;
		}
		String nodeId = context.getFailedNodeId() != null ? context.getFailedNodeId() : context.getLastNodeId();
		if (nodeId == null) {
			return null;
		}
		try {
			Map<String, Object> variables = context.getFailedVariables() != null
					? context.getFailedVariables() : context.getLastVariables();
			Object[] snapshot = VariableCodec.respSnapshot(variables);
			Integer statusCode = (Integer) snapshot[0];
			String snapshotHtml = (String) snapshot[1];
			String category = FailureClassifier.classify(context.getFailedError(), statusCode, snapshotHtml);

			ExecutionCheckpoint checkpoint = new ExecutionCheckpoint();
			checkpoint.setId(UUID.randomUUID().toString().replace("-", ""));
			checkpoint.setExecutionId(executionId);
			checkpoint.setFlowId(flowId);
			checkpoint.setFlowName(StringUtils.abbreviate(flowName, 128));
			checkpoint.setFlowXml(flowXml);
			checkpoint.setStatus(ExecutionCheckpoint.STATUS_READY);
			checkpoint.setFailedNodeId(nodeId);
			checkpoint.setFailedNodeName(StringUtils.abbreviate(
					context.getFailedNodeId() != null ? context.getFailedNodeName() : context.getLastNodeName(), 128));
			checkpoint.setVariablesJson(VariableCodec.serializeVariables(variables));
			checkpoint.setCompletedNodesJson(JSON.toJSONString(context.getCompletedNodeIds()));
			Map<String, List<Integer>> progress = new LinkedHashMap<>();
			context.getLoopProgress().forEach((id, pair) -> progress.put(id, List.of(pair[0], pair[1])));
			checkpoint.setLoopProgressJson(JSON.toJSONString(progress));
			checkpoint.setCursorJson(JSON.toJSONString(progress));
			checkpoint.setSuccessCount(context.getSuccessCount());
			checkpoint.setFailureCount(context.getFailureCount());
			checkpoint.setFailedQueueJson(JSON.toJSONString(context.getFailedQueue()));
			checkpoint.setErrorMessage(StringUtils.abbreviate(errorMessage, 8000));
			checkpoint.setFailureCategory(category);
			checkpoint.setStatusCode(statusCode);
			checkpoint.setSnapshotHtml(snapshotHtml);
			checkpoint.setLeaseVersion(0L);
			Date now = new Date();
			checkpoint.setCreateDate(now);
			checkpoint.setUpdateDate(now);
			repository.save(checkpoint);
			return checkpoint.getId();
		} catch (Exception e) {
			log.warn("checkpoint 落库失败，不影响流程执行: {}", e.getMessage());
			return null;
		}
	}

	public ExecutionCheckpoint getByExecution(String executionId) {
		if (executionId == null) {
			return null;
		}
		return repository.findFirstByExecutionIdOrderByCreateDateDesc(executionId).orElse(null);
	}

	/**
	 * 标记已续跑（写 checkpoint）：必须带抢占租约时拿到的 fencing token 做 CAS。
	 * 租约已过期被他人抢占时旧持有者命中 0 行、返回 false，不能覆盖新持有者的状态。
	 * owner/token 为空（未走租约流程）一律拒绝写入。
	 */
	@Transactional
	public boolean markConsumed(String checkpointId, String resumedExecutionId, String owner, Long token) {
		if (checkpointId == null || owner == null || token == null) {
			log.warn("checkpoint 标记已续跑被拒：缺少租约 fencing token checkpoint={}", checkpointId);
			return false;
		}
		try {
			int updated = repository.casMarkConsumed(checkpointId, owner, token, resumedExecutionId, new Date());
			if (updated == 0) {
				log.warn("checkpoint 标记已续跑被拒：租约已被抢占或状态已变更 checkpoint={} owner={}",
						checkpointId, owner);
			}
			return updated == 1;
		} catch (Exception e) {
			log.warn("checkpoint 标记已续跑失败: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * 抢占续跑租约（防双跑）：单条 CAS UPDATE（版本校验 + 无租约/已过期/同持有者），
	 * 并发抢占只有一个成功。成功返回 fencing token（=抢占后 leaseVersion），
	 * 后续续期/释放/markConsumed 必须带此 token；失败返回 null。
	 * CAS 因版本被并发改动而落空时重读重试（最多 3 次），租约被他人持有则直接失败。
	 */
	@Transactional
	public Long acquireLease(String checkpointId, String owner) {
		if (checkpointId == null || owner == null) {
			return null;
		}
		try {
			for (int attempt = 0; attempt < 3; attempt++) {
				ExecutionCheckpoint checkpoint = repository.findById(checkpointId).orElse(null);
				if (checkpoint == null || !ExecutionCheckpoint.STATUS_READY.equals(checkpoint.getStatus())) {
					return null;
				}
				Date now = new Date();
				if (checkpoint.getLeaseUntil() != null && checkpoint.getLeaseUntil().after(now)
						&& checkpoint.getLeaseOwner() != null && !checkpoint.getLeaseOwner().equals(owner)) {
					return null;
				}
				long expected = checkpoint.getLeaseVersion() == null ? 0L : checkpoint.getLeaseVersion();
				int updated = repository.casAcquireLease(checkpointId, owner, expected, now,
						new Date(now.getTime() + LEASE_MS));
				if (updated == 1) {
					return expected + 1;
				}
				// 版本已被并发改动（他人抢占/释放）：重读后再判断是否可抢
			}
			return null;
		} catch (Exception e) {
			log.warn("checkpoint 获取租约失败: {}", e.getMessage());
			return null;
		}
	}

	/**
	 * 续期租约：仅当前持有者带当前 fencing token 可续（CAS）。
	 * 已被抢占（token 失效）返回 false，调用方应停止续跑执行。
	 */
	@Transactional
	public boolean renewLease(String checkpointId, String owner, Long token) {
		if (checkpointId == null || owner == null || token == null) {
			return false;
		}
		try {
			Date now = new Date();
			return repository.casRenewLease(checkpointId, owner, token, now,
					new Date(now.getTime() + LEASE_MS)) == 1;
		} catch (Exception e) {
			log.warn("checkpoint 续期租约失败: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * 释放租约：仅当前持有者带当前 fencing token 可释放（CAS），释放同时使 token 失效。
	 * 旧持有者释放不了新持有者的租约。
	 */
	@Transactional
	public boolean releaseLease(String checkpointId, String owner, Long token) {
		if (checkpointId == null || owner == null || token == null) {
			return false;
		}
		try {
			return repository.casReleaseLease(checkpointId, owner, token, new Date()) == 1;
		} catch (Exception e) {
			log.warn("checkpoint 释放租约失败: {}", e.getMessage());
			return false;
		}
	}

	/** checkpoint 对外视图（不含流程 XML 与变量原文，快照截断展示） */
	public Map<String, Object> view(ExecutionCheckpoint checkpoint) {
		Map<String, Object> view = new LinkedHashMap<>();
		if (checkpoint == null) {
			return view;
		}
		view.put("id", checkpoint.getId());
		view.put("executionId", checkpoint.getExecutionId());
		view.put("flowId", checkpoint.getFlowId());
		view.put("flowName", checkpoint.getFlowName());
		view.put("status", checkpoint.getStatus());
		view.put("failedNodeId", checkpoint.getFailedNodeId());
		view.put("failedNodeName", checkpoint.getFailedNodeName());
		view.put("completedNodes", parseJson(checkpoint.getCompletedNodesJson()));
		view.put("loopProgress", parseJson(checkpoint.getLoopProgressJson()));
		view.put("errorMessage", checkpoint.getErrorMessage());
		view.put("failureCategory", checkpoint.getFailureCategory());
		view.put("failureCategoryLabel", FailureClassifier.label(checkpoint.getFailureCategory()));
		view.put("statusCode", checkpoint.getStatusCode());
		view.put("snapshotHtml", VariableCodec.truncate(checkpoint.getSnapshotHtml(), 5000));
		view.put("cursor", parseJson(checkpoint.getCursorJson()));
		view.put("successCount", checkpoint.getSuccessCount());
		view.put("failureCount", checkpoint.getFailureCount());
		view.put("failedQueue", parseJson(checkpoint.getFailedQueueJson()));
		view.put("leaseUntil", checkpoint.getLeaseUntil());
		view.put("resumedExecutionId", checkpoint.getResumedExecutionId());
		view.put("createDate", checkpoint.getCreateDate());
		return view;
	}

	private static Object parseJson(String json) {
		if (StringUtils.isBlank(json)) {
			return null;
		}
		try {
			return JSON.parse(json);
		} catch (Exception e) {
			return null;
		}
	}
}

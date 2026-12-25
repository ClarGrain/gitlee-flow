package org.gitlee.flow.core.service;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.repository.ExecutionRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行历史落库与统计。落库失败只告警、绝不影响流程本身的执行结果。
 */
@Service
public class ExecutionRecordService {

	private static final Logger log = LoggerFactory.getLogger(ExecutionRecordService.class);

	private static final int MAX_ERROR_LENGTH = 8000;

	private final ExecutionRecordRepository repository;

	@Value("${gitlee.execution.record-enabled:true}")
	private boolean recordEnabled;

	/** 编辑器测试运行是否也落库（triggerType=TEST），默认记录，可关 */
	@Value("${gitlee.execution.record-test:true}")
	private boolean recordTest;

	public ExecutionRecordService(ExecutionRecordRepository repository) {
		this.repository = repository;
	}

	/** 开始执行时写一行 RUNNING，返回记录 id（未启用/失败时返回 null）。 */
	@Transactional
	public String start(String flowId, String flowName, String triggerType) {
		if (!recordEnabled) {
			return null;
		}
		if (ExecutionRecord.TRIGGER_TEST.equals(triggerType) && !recordTest) {
			return null;
		}
		try {
			ExecutionRecord record = new ExecutionRecord();
			record.setId(UUID.randomUUID().toString().replace("-", ""));
			record.setFlowId(flowId);
			record.setFlowName(StringUtils.abbreviate(flowName, 128));
			record.setTriggerType(triggerType);
			record.setStatus(ExecutionRecord.STATUS_RUNNING);
			Date now = new Date();
			record.setStartTime(now);
			record.setCreateDate(now);
			repository.save(record);
			return record.getId();
		} catch (Exception e) {
			log.warn("执行历史落库(start)失败，不影响流程执行: {}", e.getMessage());
			return null;
		}
	}

	/** 执行结束回填状态/耗时/输出行数/错误信息。 */
	@Transactional
	public void finish(String recordId, boolean success, int outputCount, String errorMessage) {
		if (recordId == null) {
			return;
		}
		try {
			repository.findById(recordId).ifPresent(record -> {
				Date now = new Date();
				record.setEndTime(now);
				if (record.getStartTime() != null) {
					record.setDurationMs(Math.max(0, now.getTime() - record.getStartTime().getTime()));
				}
				record.setStatus(success ? ExecutionRecord.STATUS_SUCCESS : ExecutionRecord.STATUS_FAILED);
				record.setOutputCount(outputCount);
				record.setErrorMessage(errorMessage == null ? null
						: StringUtils.abbreviate(errorMessage, MAX_ERROR_LENGTH));
				repository.save(record);
			});
		} catch (Exception e) {
			log.warn("执行历史落库(finish)失败，不影响流程执行: {}", e.getMessage());
		}
	}

	public Page<ExecutionRecord> list(String flowId, String status, String triggerType, Integer days,
			int page, int size) {
		return repository.search(blankToNull(flowId), blankToNull(status), blankToNull(triggerType),
				fromDays(days), PageRequest.of(Math.max(0, page - 1), clampSize(size)));
	}

	public Page<ExecutionRecord> failures(String flowId, Integer days, int page, int size) {
		return list(flowId, ExecutionRecord.STATUS_FAILED, null, days, page, size);
	}

	public ExecutionRecord get(String id) {
		return repository.findById(id).orElse(null);
	}

	/**
	 * 成功率统计。flowId 为空时统计全部并附带 byFlow 分流程明细；
	 * days 为空/<=0 表示不限时间。successRate 为 0~1 小数（无已完成记录时为 null）。
	 */
	public Map<String, Object> stats(String flowId, Integer days) {
		Date from = fromDays(days);
		String fid = blankToNull(flowId);
		long total = 0, success = 0, failed = 0, running = 0, outputTotal = 0;
		double durationWeighted = 0;
		long durationCount = 0;
		for (Object[] row : repository.statsByStatus(fid, from)) {
			String status = (String) row[0];
			long count = ((Number) row[1]).longValue();
			total += count;
			if (ExecutionRecord.STATUS_SUCCESS.equals(status)) {
				success = count;
			} else if (ExecutionRecord.STATUS_FAILED.equals(status)) {
				failed = count;
			} else if (ExecutionRecord.STATUS_RUNNING.equals(status)) {
				running = count;
			}
			if (row[2] != null) {
				durationWeighted += ((Number) row[2]).doubleValue() * count;
				durationCount += count;
			}
			if (row[3] != null) {
				outputTotal += ((Number) row[3]).longValue();
			}
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("flowId", fid);
		result.put("days", days);
		result.put("total", total);
		result.put("success", success);
		result.put("failed", failed);
		result.put("running", running);
		long finished = success + failed;
		result.put("successRate", finished == 0 ? null : round4((double) success / finished));
		result.put("avgDurationMs", durationCount == 0 ? null : Math.round(durationWeighted / durationCount));
		result.put("outputTotal", outputTotal);
		result.put("lastStartTime", repository.lastStartTime(fid));
		if (fid == null) {
			List<Map<String, Object>> byFlow = new ArrayList<>();
			for (Object[] row : repository.statsByFlow(from)) {
				Map<String, Object> item = new LinkedHashMap<>();
				long flowTotal = ((Number) row[2]).longValue();
				long flowSuccess = row[3] == null ? 0 : ((Number) row[3]).longValue();
				long flowFailed = row[4] == null ? 0 : ((Number) row[4]).longValue();
				item.put("flowId", row[0]);
				item.put("flowName", row[1]);
				item.put("total", flowTotal);
				item.put("success", flowSuccess);
				item.put("failed", flowFailed);
				long flowFinished = flowSuccess + flowFailed;
				item.put("successRate", flowFinished == 0 ? null : round4((double) flowSuccess / flowFinished));
				item.put("avgDurationMs", row[5] == null ? null : Math.round(((Number) row[5]).doubleValue()));
				item.put("lastStartTime", row[6]);
				item.put("outputTotal", row[7] == null ? 0 : ((Number) row[7]).longValue());
				byFlow.add(item);
			}
			result.put("byFlow", byFlow);
		}
		return result;
	}

	private static Date fromDays(Integer days) {
		if (days == null || days <= 0) {
			return null;
		}
		Calendar calendar = Calendar.getInstance();
		calendar.add(Calendar.DAY_OF_YEAR, -days);
		return calendar.getTime();
	}

	private static String blankToNull(String value) {
		return StringUtils.isBlank(value) ? null : value.trim();
	}

	private static int clampSize(int size) {
		return Math.min(200, Math.max(1, size));
	}

	private static double round4(double value) {
		return Math.round(value * 10000) / 10000.0;
	}
}

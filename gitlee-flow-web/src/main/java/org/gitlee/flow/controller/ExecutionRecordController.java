package org.gitlee.flow.controller;

import java.util.Map;

import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.service.CheckpointService;
import org.gitlee.flow.core.service.ExecutionOutputService;
import org.gitlee.flow.core.service.ExecutionRecordService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 执行历史 / 监控接口（站内失败记录与成功率统计的数据源，前端页面由前端侧接入）。
 *
 * GET /gitlee/executions?page=1&limit=20&flowId=&status=SUCCESS|FAILED|RUNNING&triggerType=SCHEDULED|MANUAL|REST|TEST&days=7
 * GET /gitlee/executions/failures?page=1&limit=20&flowId=&days=7     仅失败记录
 * GET /gitlee/executions/{id}                                        单条详情（含 errorMessage）
 * GET /gitlee/executions/stats?flowId=&days=7                        成功率统计（flowId 空时含 byFlow 明细）
 * 列表返回 Spring Page（content/totalElements/...），与 /gitlee/list 一致。
 */
@RestController
@RequestMapping("/gitlee/executions")
public class ExecutionRecordController {

	private final ExecutionRecordService executionRecordService;

	@Autowired(required = false)
	private CheckpointService checkpointService;

	@Autowired(required = false)
	private ExecutionOutputService outputService;

	@Autowired(required = false)
	private Gitlee gitlee;

	public ExecutionRecordController(ExecutionRecordService executionRecordService) {
		this.executionRecordService = executionRecordService;
	}

	@GetMapping
	public Page<ExecutionRecord> list(
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "20") Integer size,
			@RequestParam(required = false) String flowId,
			@RequestParam(required = false) String status,
			@RequestParam(required = false) String triggerType,
			@RequestParam(required = false) Integer days) {
		return executionRecordService.list(flowId, status, triggerType, days, page, size);
	}

	@GetMapping("/failures")
	public Page<ExecutionRecord> failures(
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "20") Integer size,
			@RequestParam(required = false) String flowId,
			@RequestParam(required = false) Integer days) {
		return executionRecordService.failures(flowId, days, page, size);
	}

	@GetMapping("/stats")
	public JsonBean<Map<String, Object>> stats(
			@RequestParam(required = false) String flowId,
			@RequestParam(required = false) Integer days) {
		return new JsonBean<>(executionRecordService.stats(flowId, days));
	}

	@GetMapping("/{id}")
	public JsonBean<ExecutionRecord> get(@PathVariable String id) {
		ExecutionRecord record = executionRecordService.get(id);
		if (record == null) {
			return new JsonBean<>(0, "找不到此执行记录");
		}
		executionRecordService.markCheckpoints(java.util.List.of(record));
		return new JsonBean<>(record);
	}

	/** 按执行记录查输出数据 JSON（游标分页 limit<=500，since 增量水位） */
	@GetMapping("/{id}/outputs")
	public JsonBean<Map<String, Object>> outputs(@PathVariable String id,
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "100") Integer limit,
			@RequestParam(required = false) String cursor,
			@RequestParam(required = false) Long since) {
		return new JsonBean<>(outputService.query(id, null, page, limit, cursor, since));
	}

	/** 输出 CSV 下载（UTF-8 BOM 防 Excel 乱码） */
	@GetMapping("/{id}/outputs.csv")
	public ResponseEntity<byte[]> outputsCsv(@PathVariable String id) {
		return DataExportController.download("\uFEFF" + outputService.exportCsv(id, null),
				"execution-" + id + "-outputs.csv", "text/csv;charset=UTF-8");
	}

	/** 输出 JSONL 下载 */
	@GetMapping("/{id}/outputs.jsonl")
	public ResponseEntity<byte[]> outputsJsonl(@PathVariable String id) {
		return DataExportController.download(outputService.exportJsonl(id, null),
				"execution-" + id + "-outputs.jsonl", "application/x-ndjson;charset=UTF-8");
	}

	/** checkpoint 信息（游标/计数/失败队列/归因/快照） */
	@GetMapping("/{id}/checkpoint")
	public JsonBean<Map<String, Object>> checkpoint(@PathVariable String id) {
		ExecutionCheckpoint checkpoint = checkpointService == null ? null : checkpointService.getByExecution(id);
		if (checkpoint == null) {
			return new JsonBean<>(0, "此执行记录没有 checkpoint");
		}
		return new JsonBean<>(checkpointService.view(checkpoint));
	}

	/**
	 * 断点续跑：POST {mode: from_failure|retry_failed_queue|restart}（默认 from_failure）。
	 * 租约防双跑：已有未过期租约时返回 code=0。
	 */
	@PostMapping("/{id}/resume")
	public JsonBean<Map<String, Object>> resume(@PathVariable String id,
			@RequestBody(required = false) Map<String, Object> body) {
		ExecutionCheckpoint checkpoint = checkpointService == null ? null : checkpointService.getByExecution(id);
		if (checkpoint == null) {
			return new JsonBean<>(0, "此执行记录没有可续跑的 checkpoint");
		}
		if (!ExecutionCheckpoint.STATUS_READY.equals(checkpoint.getStatus())) {
			return new JsonBean<>(0, "checkpoint 已续跑过（状态 " + checkpoint.getStatus() + "）");
		}
		String owner = java.util.UUID.randomUUID().toString();
		// CAS 抢占租约并拿到 fencing token，续跑全程（心跳续期/结束写 checkpoint）都带此 token
		Long leaseToken = checkpointService.acquireLease(checkpoint.getId(), owner);
		if (leaseToken == null) {
			return new JsonBean<>(0, "checkpoint 正在被续跑（租约未过期），请勿双跑");
		}
		String mode = body == null || body.get("mode") == null ? null : String.valueOf(body.get("mode"));
		return new JsonBean<>(gitlee.resumeCheckpoint(checkpoint, mode, owner, leaseToken));
	}

	/** 运行中控制：暂停 */
	@PostMapping("/{id}/pause")
	public JsonBean<Boolean> pause(@PathVariable String id) {
		boolean ok = gitlee != null && gitlee.pauseExecution(id);
		return new JsonBean<>(ok ? 1 : 0, ok ? "已暂停" : "执行不在运行中", ok);
	}

	/** 运行中控制：恢复（取消暂停） */
	@PostMapping("/{id}/unpause")
	public JsonBean<Boolean> unpause(@PathVariable String id) {
		boolean ok = gitlee != null && gitlee.unpauseExecution(id);
		return new JsonBean<>(ok ? 1 : 0, ok ? "已恢复" : "执行不在运行中", ok);
	}

	/** 运行中控制：取消（停止后保存 checkpoint 可续跑） */
	@PostMapping("/{id}/cancel")
	public JsonBean<Boolean> cancel(@PathVariable String id) {
		boolean ok = gitlee != null && gitlee.cancelExecution(id);
		return new JsonBean<>(ok ? 1 : 0, ok ? "已发送取消" : "执行不在运行中", ok);
	}
}

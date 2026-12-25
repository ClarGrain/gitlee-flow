package org.gitlee.flow.controller;

import java.util.Map;

import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.service.ExecutionRecordService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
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
		return new JsonBean<>(record);
	}
}

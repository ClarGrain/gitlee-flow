package org.gitlee.flow.controller;

import java.util.List;
import java.util.Map;

import org.gitlee.flow.core.model.SelectorHealthRecord;
import org.gitlee.flow.core.service.SelectorHealthService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 选择器健康检查接口（页面 selector-health.html）：
 * GET  /selector-health/summary  -> JsonBean{todayChecks,todayAnomalies,openAlerts,
 *        scheduledEnabled,intervalMinutes,dropRatio,cooldownMinutes}
 * GET  /selector-health/flows    -> JsonBean<List<{flowId,flowName,enabled,selectorCount,url,
 *        lastStatus,lastCheckTime}>>
 * POST /selector-health/check?flowId=  检查单个流程 -> JsonBean<List<SelectorHealthRecord>>
 * POST /selector-health/check-all      检查全部含选择器流程 -> JsonBean{flows,selectors,ok,zero,drop,error,skipped,alerts}
 * GET  /selector-health/history?page=1&limit=20&flowId=&status=OK|ZERO|DROP|ERROR|SKIPPED
 *        -> Page<SelectorHealthRecord>（createDate 倒序）
 * 异常（0 匹配/骤降/抓取失败）只生成告警中心记录待人工确认，不自动修改流程；
 * 写操作 check/check-all viewer 只读角色不可调用（AuthInterceptor MUTATING）。
 */
@RestController
@RequestMapping("/selector-health")
public class SelectorHealthController {

	private final SelectorHealthService healthService;

	public SelectorHealthController(SelectorHealthService healthService) {
		this.healthService = healthService;
	}

	@GetMapping("/summary")
	public JsonBean<Map<String, Object>> summary() {
		return new JsonBean<>(healthService.summary());
	}

	@GetMapping("/flows")
	public JsonBean<List<Map<String, Object>>> flows() {
		return new JsonBean<>(healthService.flowOverview());
	}

	@PostMapping("/check")
	public JsonBean<List<SelectorHealthRecord>> check(@RequestParam String flowId) {
		try {
			return new JsonBean<>(healthService.checkFlow(flowId, SelectorHealthRecord.TRIGGER_MANUAL));
		} catch (IllegalArgumentException e) {
			return new JsonBean<>(0, e.getMessage());
		}
	}

	@PostMapping("/check-all")
	public JsonBean<Map<String, Object>> checkAll() {
		return new JsonBean<>(healthService.checkAll(SelectorHealthRecord.TRIGGER_MANUAL));
	}

	@GetMapping("/history")
	public Page<SelectorHealthRecord> history(
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "20") Integer limit,
			@RequestParam(required = false) String flowId,
			@RequestParam(required = false) String status) {
		return healthService.history(flowId, status, page, limit);
	}
}

package org.gitlee.flow.controller;

import java.util.List;
import java.util.Map;

import org.gitlee.flow.core.model.AlertRecord;
import org.gitlee.flow.core.model.AlertRule;
import org.gitlee.flow.core.service.AlertService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 告警中心接口（前端契约）：
 * GET  /alerts/rules        -> JsonBean<List<AlertRule>>
 * POST /alerts/rules/save   表单参数 id?,name,flowId,type,threshold,windowMinutes,
 *                           minSamples,webhookUrl,enabled,cooldownMinutes -> JsonBean<AlertRule>
 * POST /alerts/rules/remove?id=
 * GET  /alerts/records?page=1&limit=20&status=OPEN|ACK -> Page<AlertRecord>（createDate 倒序）
 * POST /alerts/records/ack?id= -> JsonBean<AlertRecord>
 * GET  /alerts/summary      -> JsonBean{openCount,todayCount,latest:[最多5条]}
 * Rule 字段: id,name,flowId(空=全部),type(FAILURE_RATE|CONSECUTIVE_FAILURES),
 *   threshold(double:失败率%或连续次数),windowMinutes,minSamples,webhookUrl,
 *   enabled('1'/'0'),cooldownMinutes,createDate
 * Record 字段: id,ruleId,ruleName,flowId,flowName,level(WARN|CRITICAL),message,
 *   status(OPEN|ACK),notified('1'/'0'),createDate
 * 写操作（save/remove/ack）viewer 只读角色不可调用（AuthInterceptor MUTATING）。
 */
@RestController
@RequestMapping("/alerts")
public class AlertController {

	private final AlertService alertService;

	public AlertController(AlertService alertService) {
		this.alertService = alertService;
	}

	@GetMapping("/rules")
	public JsonBean<List<AlertRule>> rules() {
		return new JsonBean<>(alertService.listRules());
	}

	@PostMapping("/rules/save")
	public JsonBean<AlertRule> saveRule(
			@RequestParam(required = false) String id,
			@RequestParam(required = false) String name,
			@RequestParam(required = false) String flowId,
			@RequestParam(required = false) String type,
			@RequestParam(required = false) Double threshold,
			@RequestParam(required = false) Integer windowMinutes,
			@RequestParam(required = false) Integer minSamples,
			@RequestParam(required = false) String webhookUrl,
			@RequestParam(required = false) String enabled,
			@RequestParam(required = false) Integer cooldownMinutes) {
		try {
			return new JsonBean<>(alertService.saveRule(id, name, flowId, type, threshold,
					windowMinutes, minSamples, webhookUrl, enabled, cooldownMinutes));
		} catch (IllegalArgumentException e) {
			return new JsonBean<>(0, e.getMessage());
		}
	}

	@PostMapping("/rules/remove")
	public JsonBean<Void> removeRule(@RequestParam String id) {
		alertService.removeRule(id);
		return new JsonBean<>(null);
	}

	@GetMapping("/records")
	public Page<AlertRecord> records(
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "20") Integer limit,
			@RequestParam(required = false) String status) {
		return alertService.listRecords(status, page, limit);
	}

	@PostMapping("/records/ack")
	public JsonBean<AlertRecord> ackRecord(@RequestParam String id) {
		AlertRecord record = alertService.ackRecord(id);
		if (record == null) {
			return new JsonBean<>(0, "找不到此告警记录");
		}
		return new JsonBean<>(record);
	}

	@GetMapping("/summary")
	public JsonBean<Map<String, Object>> summary() {
		return new JsonBean<>(alertService.summary());
	}
}

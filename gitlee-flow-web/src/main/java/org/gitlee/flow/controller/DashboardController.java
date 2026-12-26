package org.gitlee.flow.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.gitlee.flow.core.service.AlertService;
import org.gitlee.flow.core.service.DataSourceService;
import org.gitlee.flow.core.service.ExecutionRecordService;
import org.gitlee.flow.core.service.GitleeFlowService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仪表盘统计接口。
 *
 * GET /dashboard/stats -> JsonBean{data:{
 *   flowTotal, flowEnabled, dataSourceTotal,
 *   todayTotal, todaySuccess, todayFailed, todaySuccessRate(0~1, 无已完成记录时 null),
 *   last7Days: [{date,total,success,failed} x7，旧->今，零填充],
 *   recentExecutions: [最近10条 ExecutionRecord],
 *   failureTopFlows: [{flowId,flowName,failedCount} 最多5条],
 *   alerts: {openCount, todayCount}
 * }}
 */
@RestController
@RequestMapping("/dashboard")
public class DashboardController {

	private final GitleeFlowService gitleeFlowService;
	private final DataSourceService dataSourceService;
	private final ExecutionRecordService executionRecordService;
	private final AlertService alertService;

	public DashboardController(GitleeFlowService gitleeFlowService,
			DataSourceService dataSourceService,
			ExecutionRecordService executionRecordService,
			AlertService alertService) {
		this.gitleeFlowService = gitleeFlowService;
		this.dataSourceService = dataSourceService;
		this.executionRecordService = executionRecordService;
		this.alertService = alertService;
	}

	@GetMapping("/stats")
	public JsonBean<Map<String, Object>> stats() {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("flowTotal", gitleeFlowService.countAll());
		data.put("flowEnabled", gitleeFlowService.countEnabled());
		data.put("dataSourceTotal", dataSourceService.count());
		data.putAll(executionRecordService.dashboardStats());
		try {
			data.put("alerts", alertService.dashboardSummary());
		} catch (Exception e) {
			// 告警表异常（如未建表）不拖垮仪表盘
			Map<String, Object> alerts = new LinkedHashMap<>();
			alerts.put("openCount", 0L);
			alerts.put("todayCount", 0L);
			data.put("alerts", alerts);
		}
		return new JsonBean<>(data);
	}
}

package org.gitlee.flow.controller;

import java.util.Map;

import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 单节点调试（隔离执行：不落执行记录/输出/告警，去重只模拟）。
 * POST /gitlee/debug/node {xml, nodeId, variables, inputMode: manual|empty|upstream_sample,
 *                          sampleLimit: 默认10上限100, debugId, timeoutMs: 可选调试超时}
 * 隔离：副作用节点（webhook/export/executeSql 写/process/file.write）只模拟，
 * 去重本地判重，不落执行记录/输出/告警/checkpoint，不改限速/代理轮换共享状态。
 * xml 可为未保存草稿。返回输入/输出变量、预览行+schema、耗时、日志、失败归因+建议、失败快照。
 * POST /gitlee/debug/cancel/{debugId} 取消进行中的调试。
 */
@RestController
@RequestMapping("/gitlee/debug")
public class NodeDebugController {

	private final Gitlee gitlee;

	public NodeDebugController(Gitlee gitlee) {
		this.gitlee = gitlee;
	}

	@PostMapping("/node")
	@SuppressWarnings("unchecked")
	public JsonBean<Map<String, Object>> debugNode(@RequestBody Map<String, Object> body) {
		String xml = body == null ? null : (String) body.get("xml");
		String nodeId = body == null ? null : String.valueOf(body.get("nodeId"));
		if (xml == null || xml.isBlank() || nodeId == null || "null".equals(nodeId)) {
			return new JsonBean<>(0, "xml 与 nodeId 必填");
		}
		Map<String, Object> variables = body.get("variables") instanceof Map<?, ?> map
				? (Map<String, Object>) map : null;
		String inputMode = body.get("inputMode") == null ? null : String.valueOf(body.get("inputMode"));
		Integer sampleLimit = body.get("sampleLimit") instanceof Number number ? number.intValue() : null;
		String debugId = body.get("debugId") == null ? null : String.valueOf(body.get("debugId"));
		Long timeoutMs = body.get("timeoutMs") instanceof Number number ? number.longValue() : null;
		return new JsonBean<>(gitlee.debugNode(xml, nodeId, variables, inputMode, sampleLimit, debugId, timeoutMs));
	}

	@PostMapping("/cancel/{debugId}")
	public JsonBean<Boolean> cancel(@PathVariable String debugId) {
		boolean cancelled = gitlee.cancelDebug(debugId);
		return new JsonBean<>(cancelled ? 1 : 0, cancelled ? "已发送取消" : "调试不存在或已结束", cancelled);
	}
}

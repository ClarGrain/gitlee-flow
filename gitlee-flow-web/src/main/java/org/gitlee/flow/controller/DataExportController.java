package org.gitlee.flow.controller;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.gitlee.flow.core.model.ExportTask;
import org.gitlee.flow.core.service.ApiKeyService;
import org.gitlee.flow.core.service.ExecutionOutputService;
import org.gitlee.flow.core.service.ExportTaskService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据出口 + API Key 管理 + 异步导出任务。
 * 按流程查输出：GET /gitlee/flows/{flowId}/outputs?cursor=&limit=<=500&since=水位毫秒
 *   增量协议：带 since 首拉（服务端以开始时刻冻结快照上界 snapshotUntil，
 *   只返回 [since, snapshotUntil) 窗口）-> 沿 nextCursor 拉完（上界冻结在游标内，
 *   并发写入不进本次、也不被水位越过）-> 用末页 nextWatermark 作下次 since；
 *   中间页 nextWatermark 不推进。
 *               GET /gitlee/flows/{flowId}/outputs.csv | .jsonl
 * API Key（只读，管理需登录）：POST /gitlee/api-keys {name,rateLimitPerMin} 明文只返回一次；
 *   GET /gitlee/api-keys；POST /gitlee/api-keys/{id}/disable|enable|rotate
 *   数据接口可用请求头 X-API-Key 只读访问（限速 429，记审计）。
 * 异步导出：POST /gitlee/export-tasks {executionId,flowId,format:csv|json|jsonl}
 *   GET /gitlee/export-tasks/{id} 状态+签名下载链接；GET .../download?expires=&sign= 过期失效。
 */
@RestController
@RequestMapping("/gitlee")
public class DataExportController {

	private final ExecutionOutputService outputService;
	private final ApiKeyService apiKeyService;
	private final ExportTaskService exportTaskService;

	public DataExportController(ExecutionOutputService outputService, ApiKeyService apiKeyService,
			ExportTaskService exportTaskService) {
		this.outputService = outputService;
		this.apiKeyService = apiKeyService;
		this.exportTaskService = exportTaskService;
	}

	@GetMapping("/flows/{flowId}/outputs")
	public JsonBean<Map<String, Object>> flowOutputs(@PathVariable String flowId,
			@RequestParam(name = "page", defaultValue = "1") Integer page,
			@RequestParam(name = "limit", defaultValue = "100") Integer limit,
			@RequestParam(required = false) String cursor,
			@RequestParam(required = false) Long since) {
		return new JsonBean<>(outputService.query(null, flowId, page, limit, cursor, since));
	}

	@GetMapping("/flows/{flowId}/outputs.csv")
	public ResponseEntity<byte[]> flowOutputsCsv(@PathVariable String flowId) {
		return download("\uFEFF" + outputService.exportCsv(null, flowId),
				"flow-" + flowId + "-outputs.csv", "text/csv;charset=UTF-8");
	}

	@GetMapping("/flows/{flowId}/outputs.jsonl")
	public ResponseEntity<byte[]> flowOutputsJsonl(@PathVariable String flowId) {
		return download(outputService.exportJsonl(null, flowId),
				"flow-" + flowId + "-outputs.jsonl", "application/x-ndjson;charset=UTF-8");
	}

	@PostMapping("/api-keys")
	public JsonBean<Map<String, Object>> createApiKey(@RequestBody(required = false) Map<String, Object> body) {
		String name = body == null || body.get("name") == null ? null : String.valueOf(body.get("name"));
		Integer rate = body != null && body.get("rateLimitPerMin") instanceof Number number
				? number.intValue() : null;
		return new JsonBean<>(apiKeyService.create(name, rate));
	}

	@GetMapping("/api-keys")
	public JsonBean<List<Map<String, Object>>> listApiKeys() {
		return new JsonBean<>(apiKeyService.list());
	}

	@PostMapping("/api-keys/{id}/disable")
	public JsonBean<Boolean> disableApiKey(@PathVariable String id) {
		boolean ok = apiKeyService.setEnabled(id, false);
		return new JsonBean<>(ok ? 1 : 0, ok ? "已禁用" : "找不到此 API Key", ok);
	}

	@PostMapping("/api-keys/{id}/enable")
	public JsonBean<Boolean> enableApiKey(@PathVariable String id) {
		boolean ok = apiKeyService.setEnabled(id, true);
		return new JsonBean<>(ok ? 1 : 0, ok ? "已启用" : "找不到此 API Key", ok);
	}

	@PostMapping("/api-keys/{id}/rotate")
	public JsonBean<Map<String, Object>> rotateApiKey(@PathVariable String id) {
		Map<String, Object> result = apiKeyService.rotate(id);
		return result == null ? new JsonBean<>(0, "找不到此 API Key") : new JsonBean<>(result);
	}

	@PostMapping("/export-tasks")
	public JsonBean<Map<String, Object>> submitExportTask(@RequestBody Map<String, Object> body) {
		String executionId = body == null || body.get("executionId") == null ? null
				: String.valueOf(body.get("executionId"));
		String flowId = body == null || body.get("flowId") == null ? null : String.valueOf(body.get("flowId"));
		String format = body == null || body.get("format") == null ? "csv" : String.valueOf(body.get("format"));
		if (executionId == null && flowId == null) {
			return new JsonBean<>(0, "executionId 与 flowId 至少给一个");
		}
		return new JsonBean<>(exportTaskService.submit(executionId, flowId, format));
	}

	@GetMapping("/export-tasks/{id}")
	public JsonBean<Map<String, Object>> exportTask(@PathVariable String id) {
		ExportTask task = exportTaskService.get(id);
		return task == null ? new JsonBean<>(0, "找不到此导出任务") : new JsonBean<>(exportTaskService.view(task));
	}

	@GetMapping("/export-tasks/{id}/download")
	public ResponseEntity<byte[]> downloadExportTask(@PathVariable String id,
			@RequestParam long expires, @RequestParam String sign) {
		if (!exportTaskService.verify(id, expires, sign)) {
			return ResponseEntity.status(403).body("签名无效或链接已过期".getBytes(StandardCharsets.UTF_8));
		}
		ExportTask task = exportTaskService.get(id);
		if (task == null || !ExportTask.DONE.equals(task.getStatus()) || task.getContent() == null) {
			return ResponseEntity.status(404).body("导出任务未完成或不存在".getBytes(StandardCharsets.UTF_8));
		}
		String filename = "export-" + id + "." + task.getFormat();
		String contentType = "csv".equals(task.getFormat()) ? "text/csv;charset=UTF-8"
				: "jsonl".equals(task.getFormat()) ? "application/x-ndjson;charset=UTF-8"
						: "application/json;charset=UTF-8";
		return download(task.getContent(), filename, contentType);
	}

	static ResponseEntity<byte[]> download(String content, String filename, String contentType) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.parseMediaType(contentType));
		headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
		return ResponseEntity.ok().headers(headers).body(content.getBytes(StandardCharsets.UTF_8));
	}
}

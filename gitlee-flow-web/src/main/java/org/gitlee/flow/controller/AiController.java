package org.gitlee.flow.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.gitlee.flow.core.ai.AiConfigService;
import org.gitlee.flow.core.ai.AiService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 中心接口（页面 ai.html），全部返回 JsonBean（code=1 成功 / 0 失败）：
 * GET  /ai/config            -> JsonBean<Map> 配置视图（含 mode，不回显 API Key 明文）
 * POST /ai/config/save       JSON {enabled,provider,baseUrl,model,apiKey?} -> JsonBean<Map>
 *                            写操作，viewer 只读角色不可调用（AuthInterceptor MUTATING）；
 *                            apiKey 缺省/为空表示不修改已保存的 Key（由 core 处理）
 * POST /ai/test-connection   -> JsonBean<Map> 连接测试结果
 * POST /ai/generate-flow     JSON {description} -> JsonBean<Map> 流程草稿（节点链/说明/警告/XML）
 * POST /ai/selector-repair   JSON {html,selector,fieldHint} -> JsonBean<Map> 候选选择器
 * POST /ai/cleaning-advice   JSON {rows:[{...},...]} -> JsonBean<Map> 清洗建议与 operations
 * POST /ai/diagnose          JSON {errorMessage,category,statusCode,htmlSnippet} -> JsonBean<Map> 诊断步骤
 * 除配置保存外均为只读建议接口，结果须人工确认后应用，不自动修改流程。
 */
@RestController
@RequestMapping("/ai")
public class AiController {

	private static final Set<String> PROVIDERS = Set.of("local", "openai-compatible");
	private static final int MAX_DESCRIPTION = 4000;
	private static final int MAX_HTML = 1_000_000;
	private static final int MAX_ROWS = 500;
	private static final int MAX_ERROR = 8000;

	private final AiService aiService;
	private final AiConfigService aiConfigService;

	public AiController(AiService aiService, AiConfigService aiConfigService) {
		this.aiService = aiService;
		this.aiConfigService = aiConfigService;
	}

	@GetMapping("/config")
	public JsonBean<Map<String, Object>> config() {
		try {
			return new JsonBean<>(withMode(aiConfigService.view()));
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/config/save")
	public JsonBean<Map<String, Object>> saveConfig(@RequestBody(required = false) Map<String, Object> body) {
		try {
			if (body == null || body.isEmpty()) {
				throw new IllegalArgumentException("配置内容不能为空");
			}
			Object provider = body.get("provider");
			if (provider != null && !String.valueOf(provider).isBlank()
					&& !PROVIDERS.contains(String.valueOf(provider).trim())) {
				throw new IllegalArgumentException("提供商只能是 local 或 openai-compatible");
			}
			Object baseUrl = body.get("baseUrl");
			if (baseUrl != null && !String.valueOf(baseUrl).isBlank()) {
				String url = String.valueOf(baseUrl).trim();
				if (!url.startsWith("http://") && !url.startsWith("https://")) {
					throw new IllegalArgumentException("Base URL 须以 http:// 或 https:// 开头");
				}
			}
			return new JsonBean<>(withMode(aiConfigService.save(body)));
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/test-connection")
	public JsonBean<Map<String, Object>> testConnection() {
		try {
			return new JsonBean<>(aiService.testConnection());
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/generate-flow")
	public JsonBean<Map<String, Object>> generateFlow(@RequestBody(required = false) Map<String, Object> body) {
		try {
			String description = requiredText(body, "description", "请先描述要采集什么");
			if (description.length() > MAX_DESCRIPTION) {
				throw new IllegalArgumentException("描述过长（最多 " + MAX_DESCRIPTION + " 字）");
			}
			return new JsonBean<>(aiService.generateFlow(description));
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/selector-repair")
	public JsonBean<Map<String, Object>> selectorRepair(@RequestBody(required = false) Map<String, Object> body) {
		try {
			String html = requiredText(body, "html", "请粘贴页面 HTML");
			if (html.length() > MAX_HTML) {
				throw new IllegalArgumentException("HTML 过大（最多 " + MAX_HTML + " 字符），请只粘贴相关片段");
			}
			String selector = optionalText(body, "selector");
			String fieldHint = optionalText(body, "fieldHint");
			if (selector.isBlank() && fieldHint.isBlank()) {
				throw new IllegalArgumentException("请填写原选择器或字段提示");
			}
			return new JsonBean<>(aiService.selectorRepair(html, selector, fieldHint));
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/cleaning-advice")
	public JsonBean<Map<String, Object>> cleaningAdvice(@RequestBody(required = false) Map<String, Object> body) {
		try {
			Object raw = body == null ? null : body.get("rows");
			if (!(raw instanceof List<?> list) || list.isEmpty()) {
				throw new IllegalArgumentException("请提供非空的 rows 数组（JSON 对象数组）");
			}
			if (list.size() > MAX_ROWS) {
				throw new IllegalArgumentException("样本行数过多（最多 " + MAX_ROWS + " 行）");
			}
			List<Map<String, Object>> rows = new ArrayList<>(list.size());
			for (Object item : list) {
				if (!(item instanceof Map<?, ?> map)) {
					throw new IllegalArgumentException("rows 每行须是 JSON 对象");
				}
				Map<String, Object> row = new LinkedHashMap<>();
				map.forEach((k, v) -> row.put(String.valueOf(k), v));
				rows.add(row);
			}
			return new JsonBean<>(aiService.cleaningAdvice(rows));
		} catch (Exception e) {
			return error(e);
		}
	}

	@PostMapping("/diagnose")
	public JsonBean<Map<String, Object>> diagnose(@RequestBody(required = false) Map<String, Object> body) {
		try {
			String errorMessage = requiredText(body, "errorMessage", "请填写错误信息");
			if (errorMessage.length() > MAX_ERROR) {
				throw new IllegalArgumentException("错误信息过长（最多 " + MAX_ERROR + " 字）");
			}
			String category = optionalText(body, "category");
			Integer statusCode = optionalStatusCode(body == null ? null : body.get("statusCode"));
			String htmlSnippet = optionalText(body, "htmlSnippet");
			if (htmlSnippet.length() > MAX_HTML) {
				throw new IllegalArgumentException("HTML 片段过大（最多 " + MAX_HTML + " 字符）");
			}
			return new JsonBean<>(aiService.diagnose(errorMessage, category, statusCode, htmlSnippet));
		} catch (Exception e) {
			return error(e);
		}
	}

	/** 配置视图补上当前模式（本地规则 / 大模型），供页面顶部徽标使用 */
	private Map<String, Object> withMode(Map<String, Object> view) {
		Map<String, Object> result = new LinkedHashMap<>();
		if (view != null) {
			result.putAll(view);
		}
		result.putIfAbsent("mode", aiConfigService.mode());
		return result;
	}

	private static String requiredText(Map<String, Object> body, String key, String message) {
		String value = optionalText(body, key);
		if (value.isBlank()) {
			throw new IllegalArgumentException(message);
		}
		return value;
	}

	private static String optionalText(Map<String, Object> body, String key) {
		if (body == null || body.get(key) == null) {
			return "";
		}
		return String.valueOf(body.get(key)).trim();
	}

	private static Integer optionalStatusCode(Object value) {
		if (value == null || String.valueOf(value).isBlank()) {
			return null;
		}
		int code;
		try {
			code = value instanceof Number number ? number.intValue()
					: Integer.parseInt(String.valueOf(value).trim());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("状态码须是整数");
		}
		if (code < 100 || code > 599) {
			throw new IllegalArgumentException("状态码须在 100-599 之间");
		}
		return code;
	}

	private static JsonBean<Map<String, Object>> error(Exception e) {
		String message = e.getMessage();
		return new JsonBean<>(0, message == null || message.isBlank() ? "AI 服务处理失败" : message);
	}
}

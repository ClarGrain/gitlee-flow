package org.gitlee.flow.core.ai;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.AiConfig;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/**
 * OpenAI 兼容 LLM 客户端：POST {baseUrl}/chat/completions（java.net.http，无新依赖），
 * Bearer Key、model/messages/temperature=0.2，解析 choices[0].message.content。
 * 失败一律抛带原因的 IllegalStateException，由调用方（AiService/AiExecutor）回退本地规则；
 * 异常信息只含状态码与响应摘要，绝不含 API Key。
 */
@Component
public class LlmClient {

	private final AiConfigService configService;

	public LlmClient(AiConfigService configService) {
		this.configService = configService;
	}

	/** 一问一答：system/user 任一可空（空则不发该消息）。返回模型文本（已 trim）。 */
	public String chat(String system, String user) {
		AiConfig cfg = configService.get();
		if (!AiConfigService.MODE_LLM.equals(AiConfigService.modeOf(cfg))) {
			throw new IllegalStateException("LLM 未启用或配置不完整（需 enabled、provider!=local、API Key、baseUrl、model），当前为本地规则模式");
		}
		String apiKey = configService.plainApiKey();
		if (StringUtils.isBlank(apiKey)) {
			throw new IllegalStateException("未保存 API Key，无法调用 LLM");
		}
		int timeoutMs = AiConfigService.clampTimeout(
				cfg.getTimeoutMs() == null ? AiConfigService.DEFAULT_TIMEOUT_MS : cfg.getTimeoutMs());
		String endpoint = endpoint(cfg.getBaseUrl());
		String body = buildRequestBody(cfg.getModel(), system, user);
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(Math.min(timeoutMs, 15000)))
				.build();
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(endpoint))
				.timeout(Duration.ofMillis(timeoutMs))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> response;
		try {
			response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("LLM 调用被中断: " + e.getMessage(), e);
		} catch (Exception e) {
			throw new IllegalStateException("LLM 调用失败（" + endpoint + "）: " + e.getMessage(), e);
		}
		if (response.statusCode() < 200 || response.statusCode() >= 300) {
			throw new IllegalStateException("LLM 接口返回 HTTP " + response.statusCode()
					+ "（" + endpoint + "）: " + snippet(response.body()));
		}
		return parseContent(response.body());
	}

	/** {baseUrl}/chat/completions；baseUrl 已带该后缀时不重复拼。 */
	public static String endpoint(String baseUrl) {
		String base = AiConfigService.stripTrailingSlash(StringUtils.trimToEmpty(baseUrl));
		return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
	}

	public static String buildRequestBody(String model, String system, String user) {
		JSONObject root = new JSONObject();
		root.put("model", model);
		JSONArray messages = new JSONArray();
		if (StringUtils.isNotBlank(system)) {
			messages.add(message("system", system));
		}
		messages.add(message("user", user == null ? "" : user));
		root.put("messages", messages);
		root.put("temperature", 0.2);
		return root.toJSONString();
	}

	private static JSONObject message(String role, String content) {
		JSONObject m = new JSONObject();
		m.put("role", role);
		m.put("content", content);
		return m;
	}

	/** 解析 choices[0].message.content（字符串或分段数组）；结构不符抛带原因异常。 */
	public static String parseContent(String responseJson) {
		JSONObject root;
		try {
			root = JSON.parseObject(responseJson);
		} catch (Exception e) {
			throw new IllegalStateException("LLM 响应不是合法 JSON: " + snippet(responseJson), e);
		}
		if (root == null) {
			throw new IllegalStateException("LLM 响应为空");
		}
		JSONObject error = root.getJSONObject("error");
		if (error != null) {
			throw new IllegalStateException("LLM 接口报错: "
					+ StringUtils.defaultIfBlank(error.getString("message"), snippet(error.toJSONString())));
		}
		JSONArray choices = root.getJSONArray("choices");
		if (choices == null || choices.isEmpty()) {
			throw new IllegalStateException("LLM 响应无 choices: " + snippet(responseJson));
		}
		JSONObject first = choices.getJSONObject(0);
		JSONObject message = first == null ? null : first.getJSONObject("message");
		if (message == null) {
			throw new IllegalStateException("LLM 响应无 choices[0].message: " + snippet(responseJson));
		}
		Object content = message.get("content");
		if (content instanceof String s) {
			if (s.isBlank()) {
				throw new IllegalStateException("LLM 返回内容为空");
			}
			return s.trim();
		}
		if (content instanceof JSONArray parts) {
			StringBuilder sb = new StringBuilder();
			for (int i = 0; i < parts.size(); i++) {
				JSONObject part = parts.getJSONObject(i);
				if (part != null && part.getString("text") != null) {
					sb.append(part.getString("text"));
				}
			}
			if (sb.length() == 0) {
				throw new IllegalStateException("LLM 返回内容为空");
			}
			return sb.toString().trim();
		}
		throw new IllegalStateException("LLM 响应 content 类型不支持: " + snippet(responseJson));
	}

	private static String snippet(String s) {
		if (s == null) {
			return "";
		}
		String t = s.replaceAll("\\s+", " ").trim();
		return t.length() <= 500 ? t : t.substring(0, 500) + "…";
	}
}

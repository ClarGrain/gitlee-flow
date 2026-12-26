package org.gitlee.flow.core.executor.shape;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.Shape;
import org.springframework.stereotype.Component;

/**
 * Webhook 节点（shape=webhook）：向外部地址发送 HTTP 通知/回调（java.net.http）。
 *
 * 节点属性：
 *   webhook-url     表达式，求值为目标 URL，如 ${callbackUrl} 或字面量地址
 *   webhook-method  GET / POST，默认 POST
 *   webhook-body    表达式模板（POST 时作请求体；GET 忽略），如 {"name":"${name}"}
 *   webhook-headers 多行 k:v 请求头，值支持表达式，如 Authorization: Bearer ${token}
 *   webhook-timeout 超时秒数，默认 10
 *
 * 执行后变量：webhook-result（同时写 webhookResult 别名）= 响应体字符串，
 * webhook-status / webhookStatus = HTTP 状态码。
 * HTTP 状态码 >=400 或网络异常时抛异常（带状态码/原因），计入执行历史失败。
 */
@Component
public class WebhookExecutor implements ShapeExecutor, Grammerable {

	public static final String URL = "webhook-url";
	public static final String METHOD = "webhook-method";
	public static final String BODY = "webhook-body";
	public static final String HEADERS = "webhook-headers";
	public static final String TIMEOUT = "webhook-timeout";
	public static final String RESULT_VARIABLE = "webhook-result";
	public static final String STATUS_VARIABLE = "webhook-status";

	private final ExpressionEngine engine;

	public WebhookExecutor(ExpressionEngine engine) {
		this.engine = engine;
	}

	@Override
	public String supportShape() {
		return "webhook";
	}

	@Override
	public Shape shape() {
		Shape shape = new Shape();
		shape.setName("webhook");
		shape.setTitle("Webhook");
		shape.setLabel("Webhook");
		shape.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
		return shape;
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String urlExpr = node.getStringJsonValue(URL);
		if (StringUtils.isBlank(urlExpr)) {
			throw new IllegalArgumentException("Webhook 节点未配置 webhook-url");
		}
		Object urlValue = engine.execute(urlExpr, variables);
		String url = urlValue == null ? null : urlValue.toString().trim();
		if (StringUtils.isBlank(url)) {
			throw new IllegalArgumentException("Webhook 节点 webhook-url 求值为空: " + urlExpr);
		}
		String method = StringUtils.defaultIfBlank(node.getStringJsonValue(METHOD), "POST").trim().toUpperCase();
		if (!"GET".equals(method) && !"POST".equals(method)) {
			throw new IllegalArgumentException("Webhook 节点 webhook-method 只支持 GET/POST，当前: " + method);
		}
		int timeoutSeconds = NumberUtils.toInt(node.getStringJsonValue(TIMEOUT), 10);
		if (timeoutSeconds <= 0) {
			timeoutSeconds = 10;
		}

		Map<String, String> headers = new LinkedHashMap<>();
		for (Map.Entry<String, String> header : parseHeaders(node.getStringJsonValue(HEADERS)).entrySet()) {
			Object value = engine.execute(header.getValue(), variables);
			headers.put(header.getKey(), value == null ? "" : value.toString());
		}

		String body = null;
		if ("POST".equals(method) && StringUtils.isNotBlank(node.getStringJsonValue(BODY))) {
			Object bodyValue = engine.execute(node.getStringJsonValue(BODY), variables);
			body = bodyValue == null ? "" : bodyValue.toString();
		}

		if (context.isDebugMode()) {
			// 调试隔离：只展示将要发送的请求，绝不真实发送（外部副作用不可回滚）
			String simulated = "[debug simulated: webhook not sent] " + method + " " + url;
			variables.put(RESULT_VARIABLE, simulated);
			variables.put("webhookResult", simulated);
			variables.put(STATUS_VARIABLE, 0);
			variables.put("webhookStatus", 0);
			context.info("调试隔离：Webhook 未真实发送（模拟）{} {}", method, url);
			return;
		}
		context.debug("Webhook {} {}，超时{}秒", method, url, timeoutSeconds);
		HttpResponse<String> response = send(url, method, body, headers, timeoutSeconds, context);
		int status = response.statusCode();
		String responseBody = response.body() == null ? "" : response.body();
		variables.put(RESULT_VARIABLE, responseBody);
		variables.put("webhookResult", responseBody);
		variables.put(STATUS_VARIABLE, status);
		variables.put("webhookStatus", status);
		context.debug("Webhook 响应状态码:{}，响应体:{}", status, StringUtils.abbreviate(responseBody, 500));
		if (status >= 400) {
			throw new IllegalStateException("Webhook 请求失败，HTTP " + status + "，url=" + url
					+ "，响应摘要=" + StringUtils.abbreviate(responseBody, 500));
		}
	}

	/** 多行 k:v 请求头解析（按第一个冒号切分，空行/# 注释行忽略，格式错误抛异常）。 */
	public static Map<String, String> parseHeaders(String text) {
		Map<String, String> headers = new LinkedHashMap<>();
		if (StringUtils.isBlank(text)) {
			return headers;
		}
		for (String line : text.split("\\R")) {
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			int idx = trimmed.indexOf(':');
			if (idx <= 0) {
				throw new IllegalArgumentException("Webhook 请求头格式应为 k:v，当前行: " + line);
			}
			headers.put(trimmed.substring(0, idx).trim(), trimmed.substring(idx + 1).trim());
		}
		return headers;
	}

	static HttpResponse<String> send(String url, String method, String body,
			Map<String, String> headers, int timeoutSeconds) {
		return send(url, method, body, headers, timeoutSeconds, null);
	}

	/**
	 * 可取消发送：sendAsync + context 取消钩子 future.cancel(true) 断开连接；
	 * 等待线程被 interrupt 时同样 cancel future，不留后台请求继续跑。
	 */
	static HttpResponse<String> send(String url, String method, String body,
			Map<String, String> headers, int timeoutSeconds, GitleeContext context) {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(timeoutSeconds))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create(url))
				.timeout(Duration.ofSeconds(timeoutSeconds));
		headers.forEach(builder::header);
		if ("GET".equals(method)) {
			builder.GET();
		} else {
			builder.POST(body == null
					? HttpRequest.BodyPublishers.noBody()
					: HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
		}
		java.util.concurrent.CompletableFuture<HttpResponse<String>> future =
				client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		AutoCloseable hook = context == null ? null
				: context.registerCancellationHook(() -> future.cancel(true));
		try {
			return future.get();
		} catch (java.util.concurrent.CancellationException e) {
			throw e;
		} catch (java.util.concurrent.ExecutionException e) {
			Throwable cause = e.getCause() == null ? e : e.getCause();
			if (context != null && !context.isRunning()) {
				throw new java.util.concurrent.CancellationException("Webhook 请求已取消/超时停止，url=" + url);
			}
			throw new IllegalStateException("Webhook 请求失败，url=" + url + "，原因=" + cause, cause);
		} catch (InterruptedException e) {
			future.cancel(true);
			Thread.currentThread().interrupt();
			throw new java.util.concurrent.CancellationException("Webhook 请求被中断，url=" + url);
		} catch (IllegalArgumentException e) {
			// URI.create / 受限请求头等
			throw new IllegalArgumentException("Webhook 请求参数不合法，url=" + url + "，原因=" + e.getMessage(), e);
		} finally {
			if (hook != null) {
				try { hook.close(); } catch (Exception ignored) { }
			}
		}
	}

	@Override
	public List<Grammer> grammers() {
		Grammer result = new Grammer();
		result.setFunction("webhookResult");
		result.setComment("Webhook 节点的响应体字符串");
		result.setOwner("Webhook");
		Grammer status = new Grammer();
		status.setFunction("webhookStatus");
		status.setComment("Webhook 节点的 HTTP 状态码");
		status.setOwner("Webhook");
		return List.of(result, status);
	}
}

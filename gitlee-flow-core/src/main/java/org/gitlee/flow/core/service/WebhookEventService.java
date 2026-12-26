package org.gitlee.flow.core.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSON;

/**
 * Webhook 事件模型：执行结束事件 execution.finished 异步 POST 到配置地址
 * （gitlee.webhook.url，未配置不发）；配了 gitlee.webhook.secret 时带
 * X-Gitlee-Signature: sha256=HMAC(body) 签名头。发送失败只告警。
 * 事件体：{eventType, executionId, flowId, flowName, status, outputCount, failureCategory, timestamp}
 */
@Service
public class WebhookEventService {

	private static final Logger log = LoggerFactory.getLogger(WebhookEventService.class);

	@Value("${gitlee.webhook.url:}")
	private String webhookUrl;

	@Value("${gitlee.webhook.secret:}")
	private String webhookSecret;

	public void publishExecutionFinished(String executionId, String flowId, String flowName,
			String status, int outputCount, String failureCategory) {
		if (StringUtils.isBlank(webhookUrl)) {
			return;
		}
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("eventType", "execution.finished");
		event.put("executionId", executionId);
		event.put("flowId", flowId);
		event.put("flowName", flowName);
		event.put("status", status);
		event.put("outputCount", outputCount);
		event.put("failureCategory", failureCategory);
		event.put("timestamp", System.currentTimeMillis());
		String body = JSON.toJSONString(event);
		CompletableFuture.runAsync(() -> send(body));
	}

	private void send(String body) {
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(webhookUrl.trim()))
					.timeout(Duration.ofSeconds(10))
					.header("Content-Type", "application/json")
					.header("X-Gitlee-Event", "execution.finished")
					.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
			if (StringUtils.isNotBlank(webhookSecret)) {
				builder.header("X-Gitlee-Signature", "sha256=" + hmac(body));
			}
			HttpResponse<String> response = HttpClient.newHttpClient()
					.send(builder.build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() >= 400) {
				log.warn("Webhook 事件发送返回 {}: {}", response.statusCode(), webhookUrl);
			}
		} catch (Exception e) {
			log.warn("Webhook 事件发送失败 {}: {}", webhookUrl, e.getMessage());
		}
	}

	private String hmac(String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
		StringBuilder sb = new StringBuilder();
		for (byte b : digest) {
			sb.append(String.format("%02x", b));
		}
		return sb.toString();
	}
}

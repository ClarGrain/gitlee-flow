package org.gitlee.flow.core.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.gitlee.flow.core.Gitlee;

/** 第一批纯逻辑测试：失败归因/细分类、变量脱敏与快照往返、重试判定、schema、游标、API Key 哈希。 */
public class DebugCheckpointExportTest {
	public static void main(String[] args) {
		classifier();
		codec();
		retryable();
		schemaAndCursor();
		System.out.println("DebugCheckpointExportTest: all passed");
	}

	static void classifier() {
		assertEquals(FailureClassifier.LOGIN_EXPIRED,
				FailureClassifier.classify(new RuntimeException("401 Unauthorized"), 401, null), "401 login");
		assertEquals(FailureClassifier.LOGIN_EXPIRED,
				FailureClassifier.classify(null, 403, "<html>请先登录后访问</html>"), "403 login page");
		assertEquals(FailureClassifier.BLOCKED_RATE_LIMIT,
				FailureClassifier.classify(null, 429, null), "429 blocked");
		assertEquals(FailureClassifier.BLOCKED_RATE_LIMIT,
				FailureClassifier.classify(new RuntimeException("请输入验证码"), 200, null), "captcha blocked");
		assertEquals(FailureClassifier.SELECTOR_BROKEN,
				FailureClassifier.classify(new RuntimeException("selector not found: .title"), 200, null), "selector");
		assertEquals(FailureClassifier.NETWORK,
				FailureClassifier.classify(new RuntimeException("ConnectException: Connection refused"), null, null), "network");
		assertEquals(FailureClassifier.OTHER,
				FailureClassifier.classify(new RuntimeException("boom"), 200, null), "other");
		assertEquals("auth", FailureClassifier.detailedCode(FailureClassifier.LOGIN_EXPIRED, null, 401), "auth code");
		assertEquals("rate_limit", FailureClassifier.detailedCode(FailureClassifier.BLOCKED_RATE_LIMIT, null, 429), "rate code");
		assertEquals("timeout", FailureClassifier.detailedCode(FailureClassifier.NETWORK,
				new RuntimeException("SocketTimeoutException: Read timed out"), null), "timeout code");
		assertEquals("config", FailureClassifier.detailedCode(FailureClassifier.OTHER,
				new IllegalArgumentException("文件导出节点未配置 export-source"), null), "config code");
		if (FailureClassifier.suggestion("parse") == null || FailureClassifier.suggestion("parse").isBlank()) {
			throw new AssertionError("suggestion empty");
		}
	}

	static void codec() {
		Map<String, Object> vars = Map.of("title", "hello", "cookie", "abcdef123456",
				"items", List.of(Map.of("name", "a")));
		Map<String, Object> shown = VariableCodec.sanitizeVariables(vars);
		assertEquals("ab****56", shown.get("cookie"), "cookie masked");
		String json = VariableCodec.serializeVariables(vars);
		if (json.contains("abcdef123456")) throw new AssertionError("checkpoint snapshot leaks cookie");
		Map<String, Object> restored = VariableCodec.restoreVariables(json, "<html>hi</html>", 200);
		assertEquals("hello", restored.get("title"), "restore title");
		if (!restored.containsKey("resp")) throw new AssertionError("resp not rebuilt from snapshot");
		Map<String, Object> prepared = VariableCodec.prepareInputVariables(
				Map.of("resp", Map.of("html", "<p>x</p>", "statusCode", 403)));
		Object[] snapshot = VariableCodec.respSnapshot(prepared);
		assertEquals(403, snapshot[0], "fake resp status");
		assertEquals("<p>x</p>", snapshot[1], "fake resp html");
	}

	static void retryable() {
		// 通过反射调用 Gitlee.isRetryable（package-private static 在不同包不可见时跳过）
		try {
			var method = Gitlee.class.getDeclaredMethod("isRetryable", Throwable.class, Map.class);
			method.setAccessible(true);
			assertEquals(true, method.invoke(null, new RuntimeException("Connection reset"), Map.of()), "network retryable");
			assertEquals(false, method.invoke(null, new IllegalArgumentException("节点未配置 url"), Map.of()), "config not retryable");
			assertEquals(false, method.invoke(null, new RuntimeException("selector not found"), Map.of()), "selector not retryable");
			Map<String, Object> vars503 = Map.of("resp", VariableCodec.fakeResponse("err", 503));
			assertEquals(true, method.invoke(null, new RuntimeException("boom"), vars503), "503 retryable");
			Map<String, Object> vars401 = Map.of("resp", VariableCodec.fakeResponse("login", 401));
			assertEquals(false, method.invoke(null, new RuntimeException("Unauthorized"), vars401), "401 not retryable");
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	static void schemaAndCursor() {
		try {
			var method = Gitlee.class.getDeclaredMethod("schemaOf", List.class);
			method.setAccessible(true);
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> schema = (List<Map<String, Object>>) method.invoke(null,
					List.of(Map.of("name", "a", "price", 1), Map.of("name", "", "price", 2)));
			Map<String, Object> nameField = schema.stream().filter(f -> "name".equals(f.get("name"))).findFirst().orElseThrow();
			assertEquals(0.5, nameField.get("emptyRate"), "empty rate");
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
		var cursor = new ExecutionOutputService.Cursor(1700000010000L, 1700000000000L, 3, 500, "abc123");
		assertEquals(cursor, ExecutionOutputService.decodeCursor(ExecutionOutputService.encodeCursor(cursor)),
				"cursor roundtrip");
		assertEquals(null, ExecutionOutputService.decodeCursor("not-a-cursor!!"), "bad cursor");
		String hash = ApiKeyService.hash("gf_test");
		if (hash.length() != 64 || hash.contains("gf_test")) throw new AssertionError("api key hash");
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
		}
	}
}

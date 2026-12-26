package org.gitlee.flow.core.executor.shape;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.ExpressionHolder;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.executor.function.FileFunctionExecutor;
import org.gitlee.flow.core.io.HttpRequest;
import org.gitlee.flow.core.service.CredentialService;
import org.gitlee.flow.core.service.DomainRateLimitService;
import org.gitlee.flow.core.service.VariableCodec;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.utils.ThreadPool;

/**
 * 组1：调试隔离共享状态 / 快照 HTML XSS 清理 / 超时取消真停。
 * main+断言形式（离线无 JUnit 时可直接运行）。
 */
public class DebugIsolationCancelTest {

	public static void main(String[] args) throws Exception {
		contextHooksAndDeepCopy();
		snapshotSanitize();
		readOnlySql();
		debugSimulatesSideEffects();
		debugHttpSharedState();
		threadPoolShutdownNow();
		httpHelpers();
		debugNodeTimeoutAndExportSimulation();
		System.out.println("DebugIsolationCancelTest: all passed");
	}

	/* ---------- context 取消钩子 / 深拷贝 / 输出快照 ---------- */

	static void contextHooksAndDeepCopy() throws Exception {
		GitleeContext context = new GitleeContext();
		AtomicInteger hookRuns = new AtomicInteger();
		AutoCloseable hook = context.registerCancellationHook(hookRuns::incrementAndGet);
		context.requestStop("timeout");
		context.requestStop("timeout"); // 幂等
		assertEquals(1, hookRuns.get(), "hook runs once");
		assertEquals("timeout", context.getStopReason(), "stop reason");
		hook.close();
		// 已停止后注册的钩子立即执行，防注册竞态漏停连接/进程
		AtomicBoolean late = new AtomicBoolean();
		context.registerCancellationHook(() -> late.set(true));
		assertTrue(late.get(), "late hook runs immediately");
		try {
			context.checkRunning();
			throw new AssertionError("checkRunning should throw");
		} catch (CancellationException expected) {
		}
		context.setRunning(true);
		assertTrue(context.isRunning(), "context reusable after reset");

		// 深拷贝：嵌套集合原地修改不回写源（调试输入/checkpoint 快照隔离）
		Map<String, Object> nested = new HashMap<>(Map.of("name", "a"));
		List<Object> items = new ArrayList<>(List.of(nested));
		Map<String, Object> source = new HashMap<>(Map.of("items", items));
		Map<String, Object> copy = GitleeContext.deepCopyVariables(source);
		@SuppressWarnings("unchecked")
		List<Object> copiedItems = (List<Object>) copy.get("items");
		@SuppressWarnings("unchecked")
		Map<String, Object> copiedNested = (Map<String, Object>) copiedItems.get(0);
		copiedNested.put("name", "mutated");
		copiedItems.add("extra");
		assertEquals("a", nested.get("name"), "deep copy nested map isolated");
		assertEquals(1, items.size(), "deep copy list isolated");
		// 防环
		Map<String, Object> cyclic = new HashMap<>();
		cyclic.put("self", cyclic);
		assertTrue(GitleeContext.deepCopyVariables(cyclic).get("self") != cyclic, "deep copy cycle");

		// prepareInputVariables 深拷贝
		Map<String, Object> input = new HashMap<>(Map.of("items", new ArrayList<>(List.of("x"))));
		Map<String, Object> prepared = VariableCodec.prepareInputVariables(input);
		@SuppressWarnings("unchecked")
		List<Object> preparedItems = (List<Object>) prepared.get("items");
		preparedItems.add("y");
		assertEquals(1, ((List<?>) input.get("items")).size(), "debug input isolated from caller");

		// 输出快照副本
		GitleeContext out = new GitleeContext();
		out.getOutputs().add(null);
		assertEquals(0, out.getOutputs().size(), "getOutputs returns snapshot copy");
	}

	/* ---------- 快照 HTML XSS 清理 ---------- */

	static void snapshotSanitize() {
		String payload = "<html><head><meta http-equiv=\"refresh\" content=\"0;url=javascript:alert(1)\">"
				+ "<script>alert(1)</script><style>body{background:url(javascript:alert(1))}</style></head>"
				+ "<body onload=\"alert(1)\"><h1>标题</h1>"
				+ "<img src=\"https://evil.example/x.png\" onerror=\"alert(1)\">"
				+ "<a href=\"javascript:alert(1)\" onclick=\"alert(2)\">点我</a>"
				+ "<iframe srcdoc=\"<script>alert(1)</script>\"></iframe>"
				+ "<form action=\"https://evil.example\"><input type=\"submit\"></form>"
				+ "<svg onload=\"alert(1)\"></svg><p style=\"color:red\">正文</p></body></html>";
		String clean = VariableCodec.sanitizeSnapshotHtml(payload).toLowerCase();
		for (String forbidden : List.of("<script", "onerror", "onclick", "onload", "javascript:",
				"<iframe", "srcdoc", "<form", "<svg", "evil.example", "http-equiv", "<style", "style=")) {
			assertTrue(!clean.contains(forbidden), "snapshot sanitized removes " + forbidden + " -> " + clean);
		}
		assertTrue(clean.contains("标题") && clean.contains("正文"), "snapshot keeps visible text");
		assertEquals("", VariableCodec.sanitizeSnapshotHtml(null), "snapshot null");
	}

	static void readOnlySql() {
		assertTrue(ExecuteSQLExecutor.isReadOnlySql("select * from t where id=#id#"), "select readonly");
		assertTrue(ExecuteSQLExecutor.isReadOnlySql("WITH x AS (select 1) select * from x"), "with select readonly");
		assertTrue(!ExecuteSQLExecutor.isReadOnlySql("delete from t"), "delete not readonly");
		assertTrue(!ExecuteSQLExecutor.isReadOnlySql("select * from t; delete from t"), "multi statement blocked");
		assertTrue(!ExecuteSQLExecutor.isReadOnlySql("select * into outfile '/tmp/x' from t"), "outfile blocked");
		assertTrue(!ExecuteSQLExecutor.isReadOnlySql("select * from t for update"), "for update blocked");
	}

	/* ---------- 调试副作用模拟 ---------- */

	static GitleeNode node(String shape, Map<String, String> props) {
		GitleeNode node = new GitleeNode();
		node.setNodeId("3");
		node.setNodeName(shape + "-node");
		Map<String, Object> json = new HashMap<>(props);
		json.put("shape", shape);
		node.setJsonProperty(json);
		return node;
	}

	static void debugSimulatesSideEffects() throws Exception {
		ExpressionEngine engine = (expr, vars) -> expr;
		GitleeContext debug = new GitleeContext();
		debug.setDebugMode(true);

		// webhook：不发送（url 不可达也应模拟成功）
		Map<String, Object> vars = new HashMap<>();
		new WebhookExecutor(engine).execute(
				node("webhook", Map.of("webhook-url", "http://127.0.0.1:1/hook", "webhook-method", "POST")),
				debug, vars);
		assertEquals(0, vars.get("webhookStatus"), "webhook debug simulated status");
		assertTrue(String.valueOf(vars.get("webhookResult")).contains("not sent"), "webhook debug simulated");

		// process：不跑子流程（无 service 注入也不报错）
		vars.clear();
		new ProcessExecutor().execute(node("process", Map.of("flowId", "f1")), debug, vars);
		assertTrue(String.valueOf(vars.get("processResult")).contains("not executed"), "process debug simulated");

		// executeSql 写操作：不连库模拟；伪装 select 的 delete 同样模拟
		vars.clear();
		ExecuteSQLExecutor sql = new ExecuteSQLExecutor();
		setField(sql, "engine", engine);
		sql.execute(node("executeSql", Map.of("datasourceId", "ds", "sql", "delete from t",
				"statementType", "delete")), debug, vars);
		assertEquals(0, vars.get("rs"), "sql delete debug simulated");
		sql.execute(node("executeSql", Map.of("datasourceId", "ds", "sql", "delete from t",
				"statementType", "select")), debug, vars);
		assertEquals(List.of(), vars.get("rs"), "sql disguised delete debug simulated");

		// dedup：本地判重，不写正式去重库（dedupService 为 null 也能跑）
		ExpressionEngine listEngine = (expr, v) -> new ArrayList<>(List.of("a", "a", "b"));
		vars.clear();
		new DedupExecutor(listEngine, null).execute(
				node("dedup", Map.of("dedup-source", "items", "dedup-scope", "s1")), debug, vars);
		assertEquals(List.of("a", "b"), vars.get("dedupResult"), "dedup debug local dedup");
		assertEquals(1, vars.get("dedupSkipCount"), "dedup debug skip count");

		// file.write 表达式函数：调试不落盘
		Path target = Files.createTempDirectory("gf-debug").resolve("out.txt");
		ExpressionHolder.setDebugMode(true);
		try {
			FileFunctionExecutor.write(target.toString(), "secret", false);
		} finally {
			ExpressionHolder.remove();
		}
		assertTrue(!Files.exists(target), "file.write debug simulated no file");
	}

	/* ---------- 调试不改限速/告警共享状态 ---------- */

	static void debugHttpSharedState() throws Exception {
		AtomicInteger rateCalls = new AtomicInteger();
		DomainRateLimitService rate = new DomainRateLimitService(null) {
			@Override public void onTooManyRequests(String url, Long retryAfter) { rateCalls.incrementAndGet(); }
			@Override public void onSuccess(String url) { rateCalls.incrementAndGet(); }
		};
		AtomicInteger alertCalls = new AtomicInteger();
		CredentialService credential = new CredentialService(null, null, null) {
			@Override public void recordAuthAlert(String name, String message, String level) {
				alertCalls.incrementAndGet();
			}
		};
		HttpNodeSupport support = new HttpNodeSupport((expr, vars) -> expr, null);
		setField(support, "rateLimitService", rate);
		setField(support, "credentialService", credential);
		GitleeNode node = node("request", Map.of("auth-check", "1"));

		GitleeContext debug = new GitleeContext();
		debug.setDebugMode(true);
		try {
			support.afterResponse("https://example.com/", 429, Map.of("Retry-After", "60"),
					"cred1", node, debug, "", "https://example.com/login");
			throw new AssertionError("auth failure should throw");
		} catch (IllegalStateException expected) {
		}
		assertEquals(0, rateCalls.get(), "debug does not mutate rate-limit shared state");
		assertEquals(0, alertCalls.get(), "debug does not write auth alert record");
		// 调试 permit 不占正式名额：无 rate 服务调用也应直接放行
		try (AutoCloseable permit = support.acquirePermit("https://example.com/", node, debug)) {
			assertTrue(permit != null, "debug permit acquired");
		}

		GitleeContext prod = new GitleeContext();
		try {
			support.afterResponse("https://example.com/", 429, Map.of(),
					"cred1", node, prod, "", "https://example.com/login");
			throw new AssertionError("auth failure should throw (prod)");
		} catch (IllegalStateException expected) {
		}
		assertEquals(1, rateCalls.get(), "prod records 429 backoff");
		assertEquals(1, alertCalls.get(), "prod records auth alert");
	}

	/* ---------- 线程池真停 ---------- */

	static void threadPoolShutdownNow() throws Exception {
		ThreadPool pool = ThreadPool.create(1);
		CountDownLatch started = new CountDownLatch(1);
		AtomicBoolean interrupted = new AtomicBoolean();
		AtomicBoolean queuedRan = new AtomicBoolean();
		pool.submit(() -> {
			started.countDown();
			try {
				Thread.sleep(30000);
			} catch (InterruptedException e) {
				interrupted.set(true);
			}
		});
		assertTrue(started.await(5, TimeUnit.SECONDS), "pool task started");
		pool.submit(() -> queuedRan.set(true));
		long start = System.currentTimeMillis();
		pool.shutdownNow();
		pool.shutdown();
		long elapsed = System.currentTimeMillis() - start;
		assertTrue(interrupted.get(), "shutdownNow interrupts running task");
		assertTrue(!queuedRan.get(), "shutdownNow drops queued task");
		assertTrue(elapsed < 5000, "pool stops quickly, elapsed=" + elapsed);
	}

	/* ---------- HTTP 纯函数 ---------- */

	static void httpHelpers() throws Exception {
		Method encodeForm = HttpRequest.class.getDeclaredMethod("encodeForm", List.class);
		encodeForm.setAccessible(true);
		List<Object[]> data = List.of(
				new Object[] { "q", "a b&c", null, null },
				new Object[] { "page", "2", null, null });
		assertEquals("q=a+b%26c&page=2", encodeForm.invoke(null, data), "form encoding");
		Method appendQuery = HttpRequest.class.getDeclaredMethod("appendQuery", String.class, List.class);
		appendQuery.setAccessible(true);
		assertEquals("https://e.com/s?x=1&q=a+b%26c&page=2",
				appendQuery.invoke(null, "https://e.com/s?x=1", data), "query append");
		Method charsetOf = HttpRequest.class.getDeclaredMethod("charsetOf", String.class, byte[].class);
		charsetOf.setAccessible(true);
		assertEquals("GBK", charsetOf.invoke(null, "text/html; charset=GBK", new byte[0]), "charset header");
		assertEquals("UTF-8", charsetOf.invoke(null, "text/html", "<p>x</p>".getBytes()), "charset default");
	}

	/* ---------- debugNode 超时真停 + export 中央模拟 + 输入隔离 ---------- */

	static String flowXml(String shape) {
		String json = "{&quot;shape&quot;:&quot;" + shape + "&quot;}";
		return "<mxGraphModel><root>"
				+ "<mxCell id=\"0\"><JsonProperty as=\"data\">{&quot;flowName&quot;:&quot;t&quot;}</JsonProperty></mxCell>"
				+ "<mxCell id=\"1\" parent=\"0\"/>"
				+ "<mxCell id=\"2\" value=\"start\" parent=\"1\" vertex=\"1\">"
				+ "<JsonProperty as=\"data\">{&quot;shape&quot;:&quot;start&quot;}</JsonProperty></mxCell>"
				+ "<mxCell id=\"3\" value=\"target\" parent=\"1\" vertex=\"1\">"
				+ "<JsonProperty as=\"data\">" + json + "</JsonProperty></mxCell>"
				+ "<mxCell id=\"4\" parent=\"1\" edge=\"1\" source=\"2\" target=\"3\">"
				+ "<JsonProperty as=\"data\">{}</JsonProperty></mxCell>"
				+ "</root></mxGraphModel>";
	}

	static void debugNodeTimeoutAndExportSimulation() throws Exception {
		AtomicBoolean exportRan = new AtomicBoolean();
		ShapeExecutor sleepy = new ShapeExecutor() {
			public String supportShape() { return "sleepy"; }
			public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
				@SuppressWarnings("unchecked")
				List<Object> items = (List<Object>) variables.get("items");
				if (items != null) items.add("mutated-by-debug");
				try {
					Thread.sleep(30000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new CancellationException("sleep interrupted");
				}
			}
		};
		ShapeExecutor export = new ShapeExecutor() {
			public String supportShape() { return "export"; }
			public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
				exportRan.set(true);
			}
		};
		Gitlee gitlee = new Gitlee();
		setField(gitlee, "executors", List.of(sleepy, export));
		setField(gitlee, "engine", (ExpressionEngine) (expr, vars) -> expr);
		setField(gitlee, "debugMaxConcurrent", 4);
		setField(gitlee, "debugTimeoutMs", 120000L);
		Method init = Gitlee.class.getDeclaredMethod("init");
		init.setAccessible(true);
		init.invoke(gitlee);

		// 超时：300ms 看门狗真停 30s 睡眠节点，状态 TIMEOUT 且快速返回
		Map<String, Object> input = new HashMap<>(Map.of("items", new ArrayList<>(List.of("x"))));
		long start = System.currentTimeMillis();
		Map<String, Object> result = gitlee.debugNode(flowXml("sleepy"), "3", input,
				"manual", 10, "dbg-timeout", 300L);
		long elapsed = System.currentTimeMillis() - start;
		assertEquals("TIMEOUT", result.get("status"), "debug timeout status result=" + result);
		assertEquals("timeout", result.get("errorCode"), "debug timeout errorCode");
		assertTrue(elapsed < 5000, "debug timeout returns quickly, elapsed=" + elapsed);
		assertEquals(1, ((List<?>) input.get("items")).size(), "debug mutation does not pollute caller input");

		// export：中央模拟，执行器根本不被调用
		Map<String, Object> exportResult = gitlee.debugNode(flowXml("export"), "3", Map.of(),
				"manual", 10, "dbg-export", 5000L);
		assertEquals("SUCCESS", exportResult.get("status"), "export debug simulated success");
		assertTrue(!exportRan.get(), "export executor not invoked in debug");
		assertTrue(String.valueOf(((Map<?, ?>) exportResult.get("outputVariables")).get("exportResult"))
				.contains("not written"), "export debug simulated variable");
	}

	static void setField(Object target, String name, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
		}
	}

	static void assertTrue(boolean condition, String label) {
		if (!condition) {
			throw new AssertionError(label);
		}
	}
}

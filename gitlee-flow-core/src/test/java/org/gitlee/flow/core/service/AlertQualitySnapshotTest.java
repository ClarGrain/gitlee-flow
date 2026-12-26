package org.gitlee.flow.core.service;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.gitlee.flow.context.VariableSnapshot;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.plugin.PluginLoader;
import org.gitlee.flow.executor.FunctionExecutor;
import org.gitlee.flow.model.GitleeOutput;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/**
 * 告警判定 / 数据质量 / 变量快照 / 插件合并 / 线程钳制 纯逻辑测试。
 * 离线无 JUnit jar 时以 main+断言运行：
 * java -cp <core-classes:api-classes:deps> org.gitlee.flow.core.service.AlertQualitySnapshotTest
 */
public class AlertQualitySnapshotTest {

	static void eq(Object actual, Object expected, String msg) {
		if (!Objects.equals(actual, expected)) {
			throw new AssertionError(msg + " expect=" + expected + " actual=" + actual);
		}
	}

	static void isTrue(boolean value, String msg) {
		if (!value) {
			throw new AssertionError(msg);
		}
	}

	public static void main(String[] args) throws Exception {
		testAlertEvaluator();
		testDataQuality();
		testVariableSnapshot();
		testPluginMerge();
		testClampThreads();
		System.out.println("ALL PASS");
	}

	static void testAlertEvaluator() {
		// FAILURE_RATE: 窗口已完成>=minSamples 且失败率>=threshold%
		isTrue(AlertEvaluator.shouldTriggerFailureRate(10, 5, 50.0, 5), "rate 50% triggers");
		isTrue(!AlertEvaluator.shouldTriggerFailureRate(10, 4, 50.0, 5), "rate 40% no trigger");
		isTrue(!AlertEvaluator.shouldTriggerFailureRate(4, 4, 50.0, 5), "below minSamples");
		isTrue(AlertEvaluator.shouldTriggerFailureRate(1, 1, 100.0, null), "minSamples default 1");
		isTrue(!AlertEvaluator.shouldTriggerFailureRate(0, 0, 0.0, 1), "no finished no trigger");
		isTrue(!AlertEvaluator.shouldTriggerFailureRate(10, 10, null, 1), "null threshold");
		eq(AlertEvaluator.failureRatePercent(4, 1), 25.0, "rate percent");
		eq(AlertEvaluator.failureRatePercent(0, 0), 0.0, "rate percent empty");

		// CONSECUTIVE_FAILURES: 最近连续失败
		eq(AlertEvaluator.consecutiveFailures(List.of("FAILED", "FAILED", "SUCCESS", "FAILED")), 2,
				"consecutive stops at success");
		eq(AlertEvaluator.consecutiveFailures(List.of("SUCCESS", "FAILED")), 0, "consecutive zero");
		eq(AlertEvaluator.consecutiveFailures(List.of()), 0, "consecutive empty");
		eq(AlertEvaluator.consecutiveFailures(null), 0, "consecutive null");
		isTrue(AlertEvaluator.shouldTriggerConsecutive(3, 3.0), "consecutive reaches threshold");
		isTrue(!AlertEvaluator.shouldTriggerConsecutive(2, 3.0), "consecutive below threshold");
		isTrue(!AlertEvaluator.shouldTriggerConsecutive(5, 0.0), "consecutive threshold 0");

		// 冷却
		Date now = new Date(1_700_000_000_000L);
		isTrue(AlertEvaluator.inCooldown(new Date(now.getTime() - 10 * 60_000L), now, 60),
				"in cooldown");
		isTrue(!AlertEvaluator.inCooldown(new Date(now.getTime() - 61 * 60_000L), now, 60),
				"cooldown expired");
		isTrue(!AlertEvaluator.inCooldown(new Date(now.getTime() - 60_000L), now, 0),
				"cooldown 0 disabled");
		isTrue(!AlertEvaluator.inCooldown(null, now, 60), "cooldown no last");

		// 级别
		eq(AlertEvaluator.levelForFailureRate(80), "CRITICAL", "level rate critical");
		eq(AlertEvaluator.levelForFailureRate(79.9), "WARN", "level rate warn");
		eq(AlertEvaluator.levelForConsecutive(6, 3.0), "CRITICAL", "level consecutive critical");
		eq(AlertEvaluator.levelForConsecutive(3, 3.0), "WARN", "level consecutive warn");
	}

	static GitleeOutput row(Object... nameValues) {
		GitleeOutput output = new GitleeOutput();
		for (int i = 0; i < nameValues.length; i += 2) {
			output.addOutput((String) nameValues[i], nameValues[i + 1]);
		}
		return output;
	}

	static void testDataQuality() {
		DataQualityService service = new DataQualityService();

		// 无输出
		JSONObject empty = service.analyze(List.of());
		eq(empty.getIntValue("rowCount"), 0, "empty rowCount");
		eq(empty.getIntValue("fieldCount"), 0, "empty fieldCount");
		eq(empty.getDoubleValue("duplicateRate"), 0.0, "empty duplicateRate");
		eq(empty.getJSONArray("fields").size(), 0, "empty fields");
		eq(service.analyze(null).getIntValue("rowCount"), 0, "null outputs rowCount");

		List<GitleeOutput> rows = List.of(
				row("name", "a", "price", "10"),
				row("name", "a", "price", "10"),
				row("name", "b", "price", ""),
				row("name", null, "extra", "x"));
		JSONObject quality = service.analyze(rows);
		eq(quality.getIntValue("rowCount"), 4, "rowCount");
		eq(quality.getIntValue("fieldCount"), 3, "fieldCount union");
		eq(quality.getDoubleValue("duplicateRate"), 0.25, "duplicateRate 1/4");
		JSONArray fields = quality.getJSONArray("fields");
		eq(fields.getJSONObject(0).getString("name"), "name", "field order");
		eq(fields.getJSONObject(0).getDoubleValue("emptyRate"), 0.25, "name emptyRate");
		eq(fields.getJSONObject(0).getIntValue("distinctCount"), 2, "name distinct");
		JSONArray top = fields.getJSONObject(0).getJSONArray("topValues");
		eq(top.getJSONObject(0).getString("value"), "a", "top value");
		eq(top.getJSONObject(0).getLongValue("count"), 2L, "top count");
		// price: 一行空字符串 + 一行缺失 = 空 2/4
		eq(fields.getJSONObject(1).getDoubleValue("emptyRate"), 0.5, "price emptyRate");
		eq(fields.getJSONObject(1).getIntValue("distinctCount"), 1, "price distinct");

		// 字段上限 50、topValues 上限 5、值截断 100
		List<Object> many = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			many.add("f" + i);
			many.add("v" + i);
		}
		JSONObject capped = service.analyze(List.of(row(many.toArray())));
		eq(capped.getIntValue("fieldCount"), 50, "field cap 50");
		eq(capped.getJSONArray("fields").size(), 50, "fields cap 50");

		List<GitleeOutput> topRows = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			topRows.add(row("k", "val" + i));
		}
		topRows.add(row("k", "x".repeat(150)));
		JSONObject topQuality = service.analyze(topRows);
		JSONArray topValues = topQuality.getJSONArray("fields").getJSONObject(0)
				.getJSONArray("topValues");
		eq(topValues.size(), 5, "topValues cap 5");
		for (int i = 0; i < topValues.size(); i++) {
			isTrue(topValues.getJSONObject(i).getString("value").length() <= 100,
					"top value truncated");
		}
		// JSON 字符串可解析
		isTrue(JSONObject.parseObject(service.analyzeToJson(rows)).getIntValue("rowCount") == 4,
				"analyzeToJson parseable");
	}

	static void testVariableSnapshot() {
		Map<String, Object> variables = new LinkedHashMap<>();
		for (int i = 0; i < 30; i++) {
			variables.put(String.format("v%02d", i), i);
		}
		Map<String, String> snapshot = VariableSnapshot.snapshot(variables);
		eq(snapshot.size(), 20, "snapshot cap 20");
		eq(snapshot.get("v00"), "0", "snapshot sorted first");
		isTrue(!snapshot.containsKey("v29"), "snapshot drops beyond 20");

		Map<String, Object> mixed = new LinkedHashMap<>();
		mixed.put("longText", "y".repeat(500));
		mixed.put("list", List.of(1, 2, 3));
		mixed.put("map", Map.of("a", 1));
		mixed.put("complex", new Object());
		mixed.put("nothing", null);
		mixed.put("flag", true);
		Map<String, String> mixedSnapshot = VariableSnapshot.snapshot(mixed);
		eq(mixedSnapshot.get("longText").length(), 200, "snapshot truncate 200");
		eq(mixedSnapshot.get("list"), "[1,2,3]", "snapshot list json");
		isTrue(mixedSnapshot.get("map").contains("\"a\""), "snapshot map json");
		isTrue(!mixedSnapshot.containsKey("complex"), "snapshot skips complex object");
		isTrue(mixedSnapshot.containsKey("nothing") && mixedSnapshot.get("nothing") == null,
				"snapshot keeps null");
		eq(mixedSnapshot.get("flag"), "true", "snapshot boolean");
		eq(VariableSnapshot.snapshot(null).size(), 0, "snapshot null map");
		eq(VariableSnapshot.snapshot(Map.of()).size(), 0, "snapshot empty map");
	}

	static void testPluginMerge() {
		FunctionExecutor spring = () -> "string";
		FunctionExecutor spiSamePrefix = () -> "string";
		FunctionExecutor spiNew = () -> "myfunc";
		Map<String, FunctionExecutor> merged = PluginLoader.mergeByKey(
				List.of(spring), List.of(spiSamePrefix, spiNew),
				FunctionExecutor::getFunctionPrefix);
		eq(merged.size(), 2, "merge size");
		isTrue(merged.get("string") == spring, "spring wins same prefix");
		isTrue(merged.get("myfunc") == spiNew, "spi added");
		// 无插件时 ServiceLoader 加载不抛异常（comment-only services 文件）
		eq(PluginLoader.load(FunctionExecutor.class).size(), 0, "spi load empty ok");
	}

	static void testClampThreads() throws Exception {
		Gitlee gitlee = new Gitlee();
		Field maxThreads = Gitlee.class.getDeclaredField("maxThreads");
		maxThreads.setAccessible(true);
		maxThreads.setInt(gitlee, 32);
		// clampThreads 包内可见，经反射调用
		java.lang.reflect.Method clamp = Gitlee.class.getDeclaredMethod("clampThreads", int.class);
		clamp.setAccessible(true);
		eq(clamp.invoke(gitlee, 100), 32, "clamp to max");
		eq(clamp.invoke(gitlee, 0), 1, "clamp to min");
		eq(clamp.invoke(gitlee, -5), 1, "clamp negative");
		eq(clamp.invoke(gitlee, 8), 8, "clamp passthrough");
	}
}

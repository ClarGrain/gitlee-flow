package org.gitlee.flow.core.service;

import java.util.List;
import java.util.Objects;

import org.gitlee.flow.core.model.SelectorHealthRecord;
import org.gitlee.flow.core.service.SelectorHealthEvaluator.FlowSelectors;

/**
 * 选择器健康检查纯逻辑测试（提取/基线/判定），离线无 JUnit 时以 main+断言运行：
 * java -cp <core-classes:api-classes:deps> org.gitlee.flow.core.service.SelectorHealthTest
 */
public class SelectorHealthTest {

	static void eq(Object actual, Object expected, String msg) {
		if (!Objects.equals(actual, expected)) {
			throw new AssertionError(msg + " expect=" + expected + " actual=" + actual);
		}
	}

	public static void main(String[] args) {
		testParseFlow();
		testBaselineAndClassify();
		System.out.println("ALL PASS");
	}

	static String cell(int id, String value, String json) {
		return "<mxCell id=\"" + id + "\" value=\"" + value + "\" parent=\"1\" vertex=\"1\">"
				+ "<JsonProperty as=\"data\">" + json.replace("\"", "&quot;") + "</JsonProperty></mxCell>";
	}

	static void testParseFlow() {
		String xml = "<mxGraphModel><root>"
				+ cell(2, "开始", "{\"shape\":\"start\"}")
				+ cell(3, "抓取", "{\"shape\":\"request\",\"url\":\"https://example.com/list\","
						+ "\"header-name\":[\"Cookie\"],\"header-value\":[\"session=abc\"]}")
				+ cell(4, "提取", "{\"shape\":\"variable\",\"variable-name\":[\"titles\",\"links\",\"x\"],"
						+ "\"variable-value\":[\"${extract.selectors(resp.html,'.item a','text')}\","
						+ "\"${extract.selectors(resp.html,'.item a','attr','href')}\","
						+ "\"${extract.xpaths(resp.element(),'//h2/text()')}\"]}")
				+ cell(5, "渲染", "{\"shape\":\"render\",\"render-url\":\"https://example.com/dyn\","
						+ "\"render-wait-selector\":\".card\"}")
				+ "</root></mxGraphModel>";
		FlowSelectors parsed = SelectorHealthEvaluator.parseFlow(xml);
		// .item a 去重一次 + xpath + render-wait-selector = 3
		eq(parsed.selectors.size(), 3, "selector dedup count");
		eq(parsed.selectors.get(0).selector, ".item a", "css selector");
		eq(parsed.selectors.get(0).type, SelectorHealthEvaluator.TYPE_CSS, "css type");
		eq(parsed.selectors.get(1).selector, "//h2/text()", "xpath selector");
		eq(parsed.selectors.get(1).type, SelectorHealthEvaluator.TYPE_XPATH, "xpath type");
		eq(parsed.selectors.get(2).selector, ".card", "render wait selector");
		eq(parsed.target.url, "https://example.com/list", "first request url wins");
		eq(parsed.target.headers.get("Cookie"), "session=abc", "login cookie header carried");

		// 变量选择器静态不可知，不纳入；参数化 URL 保留原文由服务层记 SKIPPED
		String paramXml = "<mxGraphModel><root>"
				+ cell(3, "抓取", "{\"shape\":\"request\",\"url\":\"https://example.com/s?q=${keyword}\"}")
				+ cell(4, "提取", "{\"shape\":\"variable\",\"variable-value\":"
						+ "[\"${extract.selectors(resp.html,mySelector,'text')}\"]}")
				+ "</root></mxGraphModel>";
		FlowSelectors param = SelectorHealthEvaluator.parseFlow(paramXml);
		eq(param.selectors.size(), 0, "variable selector skipped");
		eq(param.target.url, "https://example.com/s?q=${keyword}", "param url kept");

		eq(SelectorHealthEvaluator.parseFlow(null).selectors.size(), 0, "null xml");
		eq(SelectorHealthEvaluator.parseFlow("not xml").selectors.size(), 0, "garbage xml");
	}

	static void testBaselineAndClassify() {
		eq(SelectorHealthEvaluator.baseline(List.of()), null, "no history baseline");
		eq(SelectorHealthEvaluator.baseline(List.of(10, 20, 30)), 20, "median odd");
		eq(SelectorHealthEvaluator.baseline(List.of(10, 20, 30, 40)), 25, "median even");

		eq(SelectorHealthEvaluator.classify(0, 20, 0.5, 5),
				SelectorHealthRecord.STATUS_ZERO, "zero match");
		eq(SelectorHealthEvaluator.classify(0, null, 0.5, 5),
				SelectorHealthRecord.STATUS_ZERO, "zero without baseline still anomaly");
		eq(SelectorHealthEvaluator.classify(8, 20, 0.5, 5),
				SelectorHealthRecord.STATUS_DROP, "drop over 50%");
		eq(SelectorHealthEvaluator.classify(10, 20, 0.5, 5),
				SelectorHealthRecord.STATUS_DROP, "drop exactly 50%");
		eq(SelectorHealthEvaluator.classify(15, 20, 0.5, 5),
				SelectorHealthRecord.STATUS_OK, "small drop ok");
		eq(SelectorHealthEvaluator.classify(1, 4, 0.5, 5),
				SelectorHealthRecord.STATUS_OK, "baseline below min no drop");
		eq(SelectorHealthEvaluator.classify(5, null, 0.5, 5),
				SelectorHealthRecord.STATUS_OK, "first check builds baseline");
		eq(SelectorHealthEvaluator.alertLevel(SelectorHealthRecord.STATUS_ZERO),
				"CRITICAL", "zero is critical");
		eq(SelectorHealthEvaluator.alertLevel(SelectorHealthRecord.STATUS_DROP),
				"WARN", "drop is warn");
	}
}

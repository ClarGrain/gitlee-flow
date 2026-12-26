package org.gitlee.flow.core.executor.shape;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * ExportExecutor CSV 转义测试（形式说明见 TransformExecutorTest）。
 */
public class ExportExecutorTest {

	public static void main(String[] args) {
		escapeCsv();
		formulaInjection();
		mapRowsToCsv();
		scalarRowsToCsv();
		emptyRowsToCsv();
		webhookHeadersParsing();
		System.out.println("ExportExecutorTest: all passed");
	}

	static void escapeCsv() {
		assertEquals("plain", ExportExecutor.escapeCsv("plain"), "plain");
		assertEquals("", ExportExecutor.escapeCsv(null), "null");
		assertEquals("\"a,b\"", ExportExecutor.escapeCsv("a,b"), "comma");
		assertEquals("\"a\"\"b\"", ExportExecutor.escapeCsv("a\"b"), "quote doubled");
		assertEquals("\"a\nb\"", ExportExecutor.escapeCsv("a\nb"), "newline");
		assertEquals("\"a\r\nb\"", ExportExecutor.escapeCsv("a\r\nb"), "crlf");
	}

	/** 公式注入：= + - @ \t \r 开头（及前导空格后紧跟）加单引号前缀，且保持 RFC 4180。 */
	static void formulaInjection() {
		assertEquals("'=2+5", ExportExecutor.escapeCsv("=2+5"), "equals formula");
		assertEquals("'+2+5", ExportExecutor.escapeCsv("+2+5"), "plus formula");
		assertEquals("'-2+5", ExportExecutor.escapeCsv("-2+5"), "minus formula");
		assertEquals("'@SUM(A1:A9)", ExportExecutor.escapeCsv("@SUM(A1:A9)"), "at formula");
		assertEquals("'\t=2+5", ExportExecutor.escapeCsv("\t=2+5"), "tab formula");
		assertEquals("\"'\r=2+5\"", ExportExecutor.escapeCsv("\r=2+5"), "cr formula quoted");
		assertEquals("' =2+5", ExportExecutor.escapeCsv(" =2+5"), "leading space formula");
		// 前缀后再做 RFC 4180：含逗号/引号仍正确包裹与双写
		assertEquals("\"'=a,b\"", ExportExecutor.escapeCsv("=a,b"), "formula with comma");
		assertEquals("\"'=say \"\"hi\"\"\"", ExportExecutor.escapeCsv("=say \"hi\""), "formula with quote");
		// 非首字符的触发符不误伤
		assertEquals("a=b", ExportExecutor.escapeCsv("a=b"), "equals not first");
		assertEquals("x@y", ExportExecutor.escapeCsv("x@y"), "at not first");
		assertEquals("1-2", ExportExecutor.escapeCsv("1-2"), "minus not first");
		assertEquals("", ExportExecutor.escapeCsv(""), "empty");
		// 表头与数据行都走同一转义入口
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("=cmd", "=2+5");
		row.put("name", "@evil");
		assertEquals("'=cmd,name\r\n'=2+5,'@evil\r\n", ExportExecutor.toCsv(List.of(row)),
				"header and cell formula escaped");
	}

	static void mapRowsToCsv() {
		Map<String, Object> row1 = new LinkedHashMap<>();
		row1.put("name", "张,三");
		row1.put("note", "say \"hi\"");
		Map<String, Object> row2 = new LinkedHashMap<>();
		row2.put("name", "李四");
		row2.put("age", 20);
		String csv = ExportExecutor.toCsv(List.of(row1, row2));
		assertEquals("name,note,age\r\n\"张,三\",\"say \"\"hi\"\"\",\r\n李四,,20\r\n", csv,
				"map rows union headers + escaping + missing key empty");
	}

	static void scalarRowsToCsv() {
		assertEquals("value\r\na\r\n\"b,c\"\r\n", ExportExecutor.toCsv(List.of("a", "b,c")),
				"scalar rows single value column");
		assertEquals(List.of("x"), ExportExecutor.toRows("x"), "toRows scalar wraps");
		assertEquals(List.of(), ExportExecutor.toRows(null), "toRows null empty");
	}

	static void emptyRowsToCsv() {
		assertEquals("value\r\n", ExportExecutor.toCsv(List.of()), "empty rows header only");
	}

	static void webhookHeadersParsing() {
		Map<String, String> headers = WebhookExecutor.parseHeaders(
				"Content-Type: application/json\nAuthorization: Bearer abc:def\n\n# comment\nX-Empty:");
		assertEquals("application/json", headers.get("Content-Type"), "header content-type");
		assertEquals("Bearer abc:def", headers.get("Authorization"), "header value keeps later colons");
		assertEquals("", headers.get("X-Empty"), "header empty value");
		assertEquals(3, headers.size(), "header count skips blank/comment");
		try {
			WebhookExecutor.parseHeaders("no-colon-line");
			throw new AssertionError("bad header line: expected IllegalArgumentException");
		} catch (IllegalArgumentException expected) {
			// expected
		}
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
		}
	}
}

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

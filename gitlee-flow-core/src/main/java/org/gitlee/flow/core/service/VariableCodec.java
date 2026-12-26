package org.gitlee.flow.core.service;

import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.io.GitleeResponse;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

import com.alibaba.fastjson2.JSON;

/**
 * 变量编解码：单节点调试展示、checkpoint 快照、输出落库共用。
 * - sanitize：转成可 JSON 序列化的展示值（截断长字符串/大集合，resp 展开为状态码+HTML 预览）；
 * - serializeVariables：只保留可 JSON 往返的变量（resp 等复杂对象剔除，靠快照 HTML 重建）；
 * - restoreVariables：JSON 还原变量，缺 resp 且有快照 HTML 时重建假 resp。
 */
public final class VariableCodec {

	public static final int MAX_STRING = 2000;
	public static final int MAX_ITEMS = 100;
	public static final int MAX_DEPTH = 5;
	public static final int SNAPSHOT_HTML_MAX = 20000;

	private VariableCodec() {
	}

	/** 变量表 -> 展示用 Map（键排序，值 sanitize） */
	public static Map<String, Object> sanitizeVariables(Map<String, Object> variables) {
		Map<String, Object> result = new LinkedHashMap<>();
		if (variables == null) {
			return result;
		}
		List<String> keys = new ArrayList<>();
		for (String key : variables.keySet()) {
			if (key != null) {
				keys.add(key);
			}
		}
		keys.sort(String::compareTo);
		for (String key : keys) {
			result.put(key, isSensitiveKey(key) ? mask(variables.get(key)) : sanitize(variables.get(key), 0));
		}
		return result;
	}

	public static Object sanitize(Object value, int depth) {
		if (value == null || value instanceof Number || value instanceof Boolean) {
			return value;
		}
		if (value instanceof CharSequence || value instanceof Character || value instanceof Date
				|| value instanceof Enum) {
			return truncate(String.valueOf(value), MAX_STRING);
		}
		if (value instanceof GitleeResponse resp) {
			Map<String, Object> map = new LinkedHashMap<>();
			try { map.put("statusCode", resp.getStatusCode()); } catch (Exception ignored) { }
			try { map.put("contentType", resp.getContentType()); } catch (Exception ignored) { }
			try { map.put("htmlPreview", truncate(resp.getHtml(), MAX_STRING)); } catch (Exception ignored) { }
			try {
				Map<String, Object> masked = new LinkedHashMap<>();
				resp.getCookies().forEach((k, v) -> masked.put(k, mask(v)));
				map.put("cookies", masked);
			} catch (Exception ignored) { }
			return map;
		}
		if (depth >= MAX_DEPTH) {
			return truncate(String.valueOf(value), MAX_STRING);
		}
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> result = new LinkedHashMap<>();
			int count = 0;
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (count++ >= MAX_ITEMS) {
					result.put("…", "共 " + map.size() + " 项，已截断");
					break;
				}
				result.put(String.valueOf(entry.getKey()), sanitize(entry.getValue(), depth + 1));
			}
			return result;
		}
		if (value instanceof Collection<?> collection) {
			List<Object> result = new ArrayList<>();
			int count = 0;
			for (Object item : collection) {
				if (count++ >= MAX_ITEMS) {
					result.add("…共 " + collection.size() + " 项，已截断");
					break;
				}
				result.add(sanitize(item, depth + 1));
			}
			return result;
		}
		if (value.getClass().isArray()) {
			int length = Array.getLength(value);
			List<Object> result = new ArrayList<>();
			for (int i = 0; i < Math.min(length, MAX_ITEMS); i++) {
				result.add(sanitize(Array.get(value, i), depth + 1));
			}
			if (length > MAX_ITEMS) {
				result.add("…共 " + length + " 项，已截断");
			}
			return result;
		}
		// 其它复杂对象：只给类名+截断 toString，避免序列化副作用
		String text;
		try {
			text = String.valueOf(value);
		} catch (Exception e) {
			text = "";
		}
		return value.getClass().getSimpleName() + ": " + truncate(text, 500);
	}

	/** checkpoint 快照：只保留可 JSON 往返的变量（标量/Map/集合/数组递归检查） */
	public static String serializeVariables(Map<String, Object> variables) {
		Map<String, Object> kept = new LinkedHashMap<>();
		if (variables != null) {
			for (Map.Entry<String, Object> entry : variables.entrySet()) {
				if (entry.getKey() != null && !isSensitiveKey(entry.getKey()) && isJsonSafe(entry.getValue(), 0)) {
					kept.put(entry.getKey(), entry.getValue());
				}
			}
		}
		try {
			return JSON.toJSONString(kept);
		} catch (Exception e) {
			return "{}";
		}
	}

	static boolean isJsonSafe(Object value, int depth) {
		if (value == null || value instanceof CharSequence || value instanceof Number
				|| value instanceof Boolean || value instanceof Character) {
			return true;
		}
		if (depth >= MAX_DEPTH) {
			return false;
		}
		if (value instanceof Map<?, ?> map) {
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (!(entry.getKey() instanceof CharSequence) || !isJsonSafe(entry.getValue(), depth + 1)) {
					return false;
				}
			}
			return true;
		}
		if (value instanceof Collection<?> collection) {
			for (Object item : collection) {
				if (!isJsonSafe(item, depth + 1)) {
					return false;
				}
			}
			return true;
		}
		if (value.getClass().isArray() && !(value instanceof byte[])) {
			int length = Array.getLength(value);
			for (int i = 0; i < length; i++) {
				if (!isJsonSafe(Array.get(value, i), depth + 1)) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	/** 还原 checkpoint 变量；无 resp 且有快照 HTML 时重建假 resp（供提取类节点续跑） */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> restoreVariables(String variablesJson, String snapshotHtml, Integer statusCode) {
		Map<String, Object> variables = new LinkedHashMap<>();
		if (variablesJson != null && !variablesJson.isBlank()) {
			try {
				Map<String, Object> parsed = JSON.parseObject(variablesJson, Map.class);
				if (parsed != null) {
					variables.putAll(parsed);
				}
			} catch (Exception ignored) {
			}
		}
		if (!variables.containsKey("resp") && snapshotHtml != null && !snapshotHtml.isEmpty()) {
			variables.put("resp", fakeResponse(snapshotHtml, statusCode == null ? 200 : statusCode));
		}
		return variables;
	}

	/**
	 * 输入变量预处理（单节点调试）：resp 传 {html, statusCode} 对象时转成假响应，
	 * 这样调试提取类节点可直接喂页面 HTML，不必先跑上游请求节点。
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> prepareInputVariables(Map<String, Object> input) {
		if (input == null) {
			return new LinkedHashMap<>();
		}
		// 深拷贝：调试节点对嵌套 Map/List 的原地修改不得回写调用方/共享输入
		Map<String, Object> variables = GitleeContext.deepCopyVariables(input);
		Object resp = variables.get("resp");
		if (resp instanceof Map<?, ?> map && map.containsKey("html")) {
			Object html = map.get("html");
			Object status = map.get("statusCode");
			int statusCode = status instanceof Number number ? number.intValue() : 200;
			variables.put("resp", fakeResponse(html == null ? "" : String.valueOf(html), statusCode));
		} else if (resp instanceof CharSequence html) {
			variables.put("resp", fakeResponse(html.toString(), 200));
		}
		return variables;
	}

	/** 假响应：只实现 GitleeResponse 读接口（html/statusCode/cookies/headers/contentType/bytes） */
	public static GitleeResponse fakeResponse(String html, int statusCode) {
		String body = html == null ? "" : html;
		return new GitleeResponse() {
			@Override public int getStatusCode() { return statusCode; }
			@Override public String getHtml() { return body; }
			@Override public Map<String, String> getCookies() { return Map.of(); }
			@Override public Map<String, String> getHeaders() { return Map.of(); }
			@Override public byte[] getBytes() { return body.getBytes(StandardCharsets.UTF_8); }
			@Override public String getContentType() { return "text/html; charset=UTF-8"; }
		};
	}

	/** 从变量表提取 resp 的状态码与 HTML 快照（截断）；无 resp 返回 [null, null] */
	public static Object[] respSnapshot(Map<String, Object> variables) {
		if (variables == null) {
			return new Object[] { null, null };
		}
		Object resp = variables.get("resp");
		if (resp instanceof GitleeResponse response) {
			Integer status = null;
			String html = null;
			try { status = response.getStatusCode(); } catch (Exception ignored) { }
			try { html = truncate(response.getHtml(), SNAPSHOT_HTML_MAX); } catch (Exception ignored) { }
			return new Object[] { status, html };
		}
		return new Object[] { null, null };
	}

	/** 敏感键名（cookie/token/密码/授权头等）展示与快照时脱敏 */
	public static boolean isSensitiveKey(String key) {
		if (key == null) return false;
		String k = key.toLowerCase(java.util.Locale.ROOT);
		return k.contains("cookie") || k.contains("token") || k.contains("password") || k.contains("passwd")
				|| k.contains("secret") || k.contains("authorization") || k.contains("sessionid")
				|| k.equals("auth");
	}

	public static String mask(Object value) {
		if (value == null) return null;
		String text = String.valueOf(value);
		if (text.length() <= 4) return "****";
		return text.substring(0, 2) + "****" + text.substring(text.length() - 2);
	}

	/**
	 * 失败快照 HTML 展示清理（XSS 防线之一，另一层是前端 sandbox iframe）：
	 * jsoup Safelist 白名单重构文档，脚本/事件属性/javascript: 等危险 URL、
	 * iframe/object/form/meta/base 等标签一律不保留；href/src/srcset/action 等
	 * 资源引用全部剥离，预览不向外部发请求、不跳走。原始 snapshotHtml 仍保留
	 * 供源码纯文本查看与 checkpoint resp 重建，展示预览只用本方法结果。
	 */
	public static String sanitizeSnapshotHtml(String html) {
		if (html == null || html.isEmpty()) {
			return "";
		}
		Safelist safelist = Safelist.relaxed()
				.removeTags("a", "img")
				.addTags("section", "article", "header", "footer", "main", "nav", "aside",
						"figure", "figcaption", "details", "summary", "mark", "time", "hr",
						"address", "hgroup", "s", "span", "div", "table", "thead", "tbody",
						"tfoot", "tr", "td", "th", "caption", "colgroup", "col");
		Document dirty = Jsoup.parseBodyFragment(truncate(html, SNAPSHOT_HTML_MAX));
		Document clean = new Cleaner(safelist).clean(dirty);
		// 纵深：白名单后仍剥离一切资源/导航/样式/事件属性
		for (Element element : clean.body().getAllElements()) {
			List<String> remove = new ArrayList<>();
			element.attributes().forEach(attr -> {
				String key = attr.getKey().toLowerCase(java.util.Locale.ROOT);
				String value = attr.getValue() == null ? "" : attr.getValue().trim().toLowerCase(java.util.Locale.ROOT);
				if (key.startsWith("on") || key.equals("href") || key.equals("src")
						|| key.equals("srcset") || key.equals("action") || key.equals("formaction")
						|| key.equals("style") || key.equals("background") || key.equals("poster")
						|| key.equals("data") || key.equals("xlink:href") || key.equals("srcdoc")
						|| value.startsWith("javascript:") || value.startsWith("vbscript:")
						|| value.startsWith("data:text/html")) {
					remove.add(attr.getKey());
				}
			});
			remove.forEach(element::removeAttr);
		}
		return clean.body().html();
	}

	public static String truncate(String value, int max) {
		if (value == null) {
			return null;
		}
		return value.length() <= max ? value : value.substring(0, max);
	}
}

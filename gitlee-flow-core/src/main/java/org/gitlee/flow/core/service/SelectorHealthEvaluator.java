package org.gitlee.flow.core.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.gitlee.flow.core.model.SelectorHealthRecord;

import com.alibaba.fastjson2.JSON;

/**
 * 选择器健康检查纯逻辑：从流程 XML 提取选择器与目标页面、基线中位数、异常判定。
 * 不访问网络/数据库，便于离线单测（SelectorHealthTest）。
 *
 * 提取来源：
 * 1) 表达式 extract.selector(s)(resp.html,'.item a',...) 的字面量第二参（CSS），
 *    extract.xpath(s)(...,'//h2') 为 XPATH；选择器为变量/拼接表达式时无法静态确定，跳过；
 * 2) 节点配置里键名含 selector 的字符串字段（如 render-wait-selector），含 xpath 的按 XPATH。
 * 同一流程内相同选择器只检查一次（保留首次出现的节点）。
 * 检查对象为流程中首个请求/渲染节点的 URL（及其请求头，含登录态 Cookie，仅用于抓取不落库不打日志）；
 * URL 含 ${参数} 时记 SKIPPED，提示改用参数化试跑/选择器测试人工验证。
 */
public final class SelectorHealthEvaluator {

	public static final String TYPE_CSS = "CSS";
	public static final String TYPE_XPATH = "XPATH";

	/** 骤降判定默认：匹配数 <= 基线 * (1-0.5) 且基线 >= 5 */
	public static final double DEFAULT_DROP_RATIO = 0.5;
	public static final int DEFAULT_MIN_BASELINE = 5;

	private static final Pattern CELL = Pattern.compile(
			"<mxCell\\s+([^>]*?)>(.*?)</mxCell>", Pattern.DOTALL);
	private static final Pattern JSON_PROPERTY = Pattern.compile(
			"<JsonProperty[^>]*>(.*?)</JsonProperty>", Pattern.DOTALL);
	private static final Pattern ATTR = Pattern.compile("(\\w+)=\"([^\"]*)\"");

	private SelectorHealthEvaluator() {
	}

	/** 一个待检查选择器 */
	public static final class SelectorRef {
		public final String nodeId;
		public final String nodeName;
		public final String selector;
		public final String type;

		SelectorRef(String nodeId, String nodeName, String selector, String type) {
			this.nodeId = nodeId;
			this.nodeName = nodeName;
			this.selector = selector;
			this.type = type;
		}
	}

	/** 检查目标页面：首个请求/渲染节点的 URL 与请求头 */
	public static final class TargetPage {
		public final String url;
		public final Map<String, String> headers;
		/** 节点 credential 字段引用的登录态凭据（id/名称），无则 null */
		public final String credentialRef;

		TargetPage(String url, Map<String, String> headers, String credentialRef) {
			this.url = url;
			this.headers = headers;
			this.credentialRef = credentialRef;
		}
	}

	/** 流程 XML 解析结果 */
	public static final class FlowSelectors {
		public final List<SelectorRef> selectors = new ArrayList<>();
		public TargetPage target;
	}

	public static FlowSelectors parseFlow(String xml) {
		FlowSelectors result = new FlowSelectors();
		if (xml == null || xml.isBlank()) {
			return result;
		}
		Map<String, SelectorRef> dedup = new LinkedHashMap<>();
		Matcher cells = CELL.matcher(xml);
		while (cells.find()) {
			Map<String, String> attrs = new LinkedHashMap<>();
			Matcher attrMatcher = ATTR.matcher(cells.group(1));
			while (attrMatcher.find()) {
				attrs.put(attrMatcher.group(1), unescape(attrMatcher.group(2)));
			}
			Matcher jsonMatcher = JSON_PROPERTY.matcher(cells.group(2));
			if (!jsonMatcher.find()) {
				continue;
			}
			Map<String, Object> data;
			try {
				data = JSON.parseObject(unescape(jsonMatcher.group(1)));
			} catch (Exception e) {
				continue; // 单个节点配置损坏不阻断整流程检查
			}
			if (data == null) {
				continue;
			}
			String nodeId = attrs.getOrDefault("id", "");
			String nodeName = attrs.getOrDefault("value", "");
			collectFromValue(data, nodeId, nodeName, dedup);
			if (result.target == null) {
				result.target = targetOf(data);
			}
		}
		result.selectors.addAll(dedup.values());
		return result;
	}

	private static void collectFromValue(Object value, String nodeId, String nodeName,
			Map<String, SelectorRef> dedup) {
		if (value instanceof Map<?, ?> map) {
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				String key = String.valueOf(entry.getKey());
				Object v = entry.getValue();
				String lower = key.toLowerCase();
				if (v instanceof String s && !s.isBlank() && !s.contains("${")) {
					if (lower.contains("xpath")) {
						add(dedup, nodeId, nodeName, s.trim(), TYPE_XPATH);
						continue;
					}
					if (lower.contains("selector")) {
						add(dedup, nodeId, nodeName, s.trim(), TYPE_CSS);
						continue;
					}
				}
				collectFromValue(v, nodeId, nodeName, dedup);
			}
		} else if (value instanceof List<?> list) {
			for (Object item : list) {
				collectFromValue(item, nodeId, nodeName, dedup);
			}
		} else if (value instanceof String s) {
			extractFromExpression(s, "extract.selector", TYPE_CSS, nodeId, nodeName, dedup);
			extractFromExpression(s, "extract.xpath", TYPE_XPATH, nodeId, nodeName, dedup);
		}
	}

	private static void add(Map<String, SelectorRef> dedup, String nodeId, String nodeName,
			String selector, String type) {
		if (selector == null || selector.isBlank()) {
			return;
		}
		dedup.putIfAbsent(type + "\n" + selector,
				new SelectorRef(nodeId, nodeName, selector, type));
	}

	/**
	 * 解析 extract.selector(s)(第一参, '选择器', ...) / extract.xpath(s)(...)，
	 * 第二参必须是字符串字面量才纳入检查（变量选择器静态不可知）。
	 */
	static void extractFromExpression(String expr, String prefix, String type,
			String nodeId, String nodeName, Map<String, SelectorRef> dedup) {
		int from = 0;
		while (true) {
			int idx = expr.indexOf(prefix, from);
			if (idx < 0) {
				return;
			}
			int p = idx + prefix.length();
			if (p < expr.length() && expr.charAt(p) == 's') {
				p++; // selectors / xpaths 复数形式
			}
			while (p < expr.length() && Character.isWhitespace(expr.charAt(p))) {
				p++;
			}
			if (p >= expr.length() || expr.charAt(p) != '(') {
				from = idx + prefix.length();
				continue;
			}
			List<String> args = splitArgs(expr, p);
			if (args.size() >= 2) {
				String literal = stringLiteral(args.get(1).trim());
				if (literal != null) {
					add(dedup, nodeId, nodeName, literal, type);
				}
			}
			from = p + 1;
		}
	}

	/** 从 '(' 处按顶层逗号切分参数（尊重引号与括号嵌套，如 resp.element()） */
	static List<String> splitArgs(String expr, int openParen) {
		List<String> args = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int depth = 0;
		char quote = 0;
		for (int i = openParen; i < expr.length(); i++) {
			char c = expr.charAt(i);
			if (quote != 0) {
				current.append(c);
				if (c == '\\' && i + 1 < expr.length()) {
					current.append(expr.charAt(++i));
				} else if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
				current.append(c);
			} else if (c == '(') {
				depth++;
				if (depth > 1) {
					current.append(c);
				}
			} else if (c == ')') {
				depth--;
				if (depth == 0) {
					args.add(current.toString());
					return args;
				}
				current.append(c);
			} else if (c == ',' && depth == 1) {
				args.add(current.toString());
				current.setLength(0);
			} else {
				current.append(c);
			}
		}
		return args;
	}

	/** 参数是完整字符串字面量时返回其值，否则 null */
	static String stringLiteral(String arg) {
		if (arg.length() < 2) {
			return null;
		}
		char q = arg.charAt(0);
		if ((q != '\'' && q != '"') || arg.charAt(arg.length() - 1) != q) {
			return null;
		}
		String inner = arg.substring(1, arg.length() - 1);
		// 字面量后拼接（如 '.item' + suffix）时末尾引号不是结尾，已在上面排除；
		// 内部出现未转义同种引号说明不是单一字面量
		for (int i = 0; i < inner.length(); i++) {
			if (inner.charAt(i) == q && (i == 0 || inner.charAt(i - 1) != '\\')) {
				return null;
			}
		}
		return inner.replace("\\" + q, String.valueOf(q)).replace("\\\\", "\\");
	}

	private static TargetPage targetOf(Map<String, Object> data) {
		Object shape = data.get("shape");
		String url = null;
		if ("request".equals(shape)) {
			url = stringValue(data.get("url"));
		} else if ("render".equals(shape)) {
			url = stringValue(data.get("render-url"));
		}
		if (url == null || url.isBlank()) {
			return null;
		}
		Map<String, String> headers = new LinkedHashMap<>();
		List<?> names = listValue(data.get("header-name"));
		List<?> values = listValue(data.get("header-value"));
		for (int i = 0; i < names.size() && i < values.size(); i++) {
			String name = stringValue(names.get(i));
			String value = stringValue(values.get(i));
			if (name != null && !name.isBlank() && value != null && !value.contains("${")) {
				headers.put(name.trim(), value);
			}
		}
		String credential = stringValue(data.get("credential"));
		return new TargetPage(url.trim(), headers,
				credential == null || credential.isBlank() || credential.contains("${")
						? null : credential.trim());
	}

	private static String stringValue(Object v) {
		return v instanceof String s ? s : null;
	}

	private static List<?> listValue(Object v) {
		return v instanceof List<?> list ? list : List.of();
	}

	/** 基线：最近有效匹配数中位数；无历史返回 null */
	public static Integer baseline(List<Integer> recentCounts) {
		if (recentCounts == null || recentCounts.isEmpty()) {
			return null;
		}
		List<Integer> sorted = new ArrayList<>(recentCounts);
		sorted.removeIf(c -> c == null);
		if (sorted.isEmpty()) {
			return null;
		}
		sorted.sort(null);
		int mid = sorted.size() / 2;
		if (sorted.size() % 2 == 1) {
			return sorted.get(mid);
		}
		return (sorted.get(mid - 1) + sorted.get(mid)) / 2;
	}

	/** 异常判定：0 匹配=ZERO；基线足够大且跌幅达到 dropRatio=DROP；其余 OK */
	public static String classify(int matchCount, Integer baseline, double dropRatio, int minBaseline) {
		if (matchCount <= 0) {
			return SelectorHealthRecord.STATUS_ZERO;
		}
		if (baseline != null && baseline >= Math.max(1, minBaseline)
				&& matchCount <= baseline * (1 - clampRatio(dropRatio))) {
			return SelectorHealthRecord.STATUS_DROP;
		}
		return SelectorHealthRecord.STATUS_OK;
	}

	public static boolean isAnomaly(String status) {
		return SelectorHealthRecord.STATUS_ZERO.equals(status)
				|| SelectorHealthRecord.STATUS_DROP.equals(status)
				|| SelectorHealthRecord.STATUS_ERROR.equals(status);
	}

	/** 告警级别：0 匹配为 CRITICAL，骤降/抓取失败为 WARN */
	public static String alertLevel(String status) {
		return SelectorHealthRecord.STATUS_ZERO.equals(status) ? "CRITICAL" : "WARN";
	}

	static double clampRatio(double ratio) {
		if (Double.isNaN(ratio) || ratio <= 0) {
			return DEFAULT_DROP_RATIO;
		}
		return Math.min(0.99, ratio);
	}

	/** XML 实体反转义（JsonProperty 内容与属性值） */
	static String unescape(String s) {
		if (s == null) {
			return null;
		}
		return s.replace("&quot;", "\"")
				.replace("&#x27;", "'")
				.replace("&#39;", "'")
				.replace("&apos;", "'")
				.replace("&lt;", "<")
				.replace("&gt;", ">")
				.replace("&amp;", "&");
	}
}

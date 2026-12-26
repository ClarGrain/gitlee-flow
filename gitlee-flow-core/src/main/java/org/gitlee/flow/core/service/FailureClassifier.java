package org.gitlee.flow.core.service;

import java.util.Locale;

import org.apache.commons.lang3.exception.ExceptionUtils;

/**
 * 失败归因（纯逻辑可测试）：基于 HTTP 状态码、异常类型/关键词、页面内容关键词分类。
 * 分类：LOGIN_EXPIRED 登录失效 / BLOCKED_RATE_LIMIT 被封限流 / SELECTOR_BROKEN 选择器失效 /
 * NETWORK 网络 / OTHER 其他。判定顺序：明确关键词优先于状态码兜底，
 * 例如 403 页面写着「请先登录」归登录失效，写着验证码/访问过于频繁归被封限流。
 */
public final class FailureClassifier {

	public static final String LOGIN_EXPIRED = "LOGIN_EXPIRED";
	public static final String BLOCKED_RATE_LIMIT = "BLOCKED_RATE_LIMIT";
	public static final String SELECTOR_BROKEN = "SELECTOR_BROKEN";
	public static final String NETWORK = "NETWORK";
	public static final String OTHER = "OTHER";

	private FailureClassifier() {
	}

	public static String label(String category) {
		if (category == null) {
			return "其他";
		}
		return switch (category) {
			case LOGIN_EXPIRED -> "登录失效";
			case BLOCKED_RATE_LIMIT -> "被封/限流";
			case SELECTOR_BROKEN -> "选择器失效";
			case NETWORK -> "网络";
			default -> "其他";
		};
	}

	/** @param statusCode resp 状态码（无响应时 null）；@param html 失败页面 HTML（可空，只看前 20000 字符） */
	public static String classify(Throwable error, Integer statusCode, String html) {
		String text = "";
		if (error != null) {
			Throwable root = ExceptionUtils.getRootCause(error);
			text = (error.getClass().getName() + " " + String.valueOf(error.getMessage()) + " "
					+ (root == null ? "" : root.getClass().getName() + " " + String.valueOf(root.getMessage())))
					.toLowerCase(Locale.ROOT);
		}
		String page = html == null ? "" : html.substring(0, Math.min(html.length(), 20000)).toLowerCase(Locale.ROOT);

		// 1) 登录失效：异常或页面明确提示登录/session
		if (containsAny(text, "unauthorized", "not logged in", "login required", "session expired",
				"登录失效", "未登录", "请先登录", "请登录", "登录过期")
				|| containsAny(page, "请先登录", "请登录后", "登录已过期", "login required", "session expired")) {
			return LOGIN_EXPIRED;
		}
		// 2) 被封/限流：验证码、频繁、封禁、429
		if (containsAny(text, "too many requests", "rate limit", "rate-limit", "captcha", "forbidden",
				"blocked", "访问过于频繁", "操作过于频繁", "验证码", "被封", "限流", "人机验证", "滑块验证")
				|| containsAny(page, "访问过于频繁", "操作过于频繁", "请输入验证码", "人机验证", "滑块验证",
						"too many requests", "rate limit")) {
			return BLOCKED_RATE_LIMIT;
		}
		// 3) 选择器失效：元素找不到 / xpath / css 选择器解析或求值为空相关
		if (containsAny(text, "selector", "xpath", "no such element", "element not found", "not found element",
				"选择器", "未找到元素", "元素不存在", "indexoutofboundsexception", "nullpointerexception")
				&& containsAny(text, "selector", "xpath", "element", "选择器", "元素", "extract", "select")) {
			return SELECTOR_BROKEN;
		}
		if (containsAny(text, "selector", "xpath", "no such element", "选择器")) {
			return SELECTOR_BROKEN;
		}
		// 4) 网络：连接/超时/DNS/SSL/IO
		if (containsAny(text, "sockettimeout", "connectexception", "unknownhost", "connection reset",
				"connection refused", "timed out", "timeout", "sslhandshake", "ssl exception", "socketexception",
				"network", "网络", "连接超时", "连接失败", "httpstatusexception")) {
			return NETWORK;
		}
		// 5) 状态码兜底
		if (statusCode != null) {
			if (statusCode == 401) {
				return LOGIN_EXPIRED;
			}
			if (statusCode == 403 || statusCode == 429) {
				return BLOCKED_RATE_LIMIT;
			}
			if (statusCode == 502 || statusCode == 503 || statusCode == 504 || statusCode == 408) {
				return NETWORK;
			}
		}
		return OTHER;
	}

	/** 细分类（伙伴验收口径）：config/network/http/timeout/auth/rate_limit/parse/upstream/internal */
	public static String detailedCode(String category, Throwable error, Integer statusCode) {
		String text = error == null ? "" : (error.getClass().getName() + " " + String.valueOf(error.getMessage()))
				.toLowerCase(java.util.Locale.ROOT);
		if (containsAny(text, "未配置", "不合法", "只支持", "求值为空", "未知节点类型", "找不到节点", "config")) {
			return "config";
		}
		if (containsAny(text, "timeout", "timed out", "超时")) {
			return "timeout";
		}
		if (LOGIN_EXPIRED.equals(category)) return "auth";
		if (BLOCKED_RATE_LIMIT.equals(category)) return "rate_limit";
		if (SELECTOR_BROKEN.equals(category) || containsAny(text, "parse", "json", "解析")) return "parse";
		if (NETWORK.equals(category)) return "network";
		if (statusCode != null && statusCode >= 400) return "http";
		if (containsAny(text, "upstream", "上游", "变量不存在", "not defined", "undefined")) return "upstream";
		return "internal";
	}

	public static String suggestion(String detailedCode) {
		if (detailedCode == null) return "查看失败快照与日志定位原因";
		return switch (detailedCode) {
			case "config" -> "检查节点必填属性与表达式配置是否完整合法";
			case "network" -> "检查目标站可达性、代理与 DNS，稍后重试";
			case "http" -> "查看失败快照确认状态码含义，核对 URL/请求头/参数";
			case "timeout" -> "调大节点 timeout，或检查目标站响应速度与代理";
			case "auth" -> "更新 Cookie/登录态后重试，确认账号未被登出";
			case "rate_limit" -> "降低频率/并发、换代理或账号，等待限流解除";
			case "parse" -> "对照失败快照检查选择器/XPath/JSON 路径是否已变更";
			case "upstream" -> "先调试上游节点，确认输入变量已正确产出";
			default -> "查看失败快照与日志定位原因";
		};
	}

	private static boolean containsAny(String text, String... keywords) {
		for (String keyword : keywords) {
			if (text.contains(keyword)) {
				return true;
			}
		}
		return false;
	}
}

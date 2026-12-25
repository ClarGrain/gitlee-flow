package org.gitlee.flow.core.http;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 内置反爬常用请求头模板。节点/全局配置 header-template 填模板 id 即可，
 * 显式配置的 header-name/header-value 优先级更高（可覆盖模板同名头）。
 * 特殊 id：random = 每次请求随机选一套浏览器模板；none/空 = 不套模板。
 */
public final class HeaderTemplates {

	public record Template(String id, String name, String description, Map<String, String> headers) {
	}

	private static final Map<String, Template> TEMPLATES = new LinkedHashMap<>();

	private HeaderTemplates() {
	}

	private static void register(String id, String name, String description, String... headerPairs) {
		Map<String, String> headers = new LinkedHashMap<>();
		for (int i = 0; i + 1 < headerPairs.length; i += 2) {
			headers.put(headerPairs[i], headerPairs[i + 1]);
		}
		TEMPLATES.put(id, new Template(id, name, description, headers));
	}

	private static final String ACCEPT_HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8";
	private static final String ACCEPT_LANG_ZH = "zh-CN,zh;q=0.9,en;q=0.8";

	static {
		register("chrome-windows", "Chrome / Windows", "桌面 Chrome 常见请求头",
				"User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1",
				"Sec-Ch-Ua", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
				"Sec-Ch-Ua-Mobile", "?0",
				"Sec-Ch-Ua-Platform", "\"Windows\"",
				"Sec-Fetch-Dest", "document",
				"Sec-Fetch-Mode", "navigate",
				"Sec-Fetch-Site", "none",
				"Sec-Fetch-User", "?1");
		register("chrome-mac", "Chrome / macOS", "桌面 Chrome (macOS) 常见请求头",
				"User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1",
				"Sec-Ch-Ua", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
				"Sec-Ch-Ua-Mobile", "?0",
				"Sec-Ch-Ua-Platform", "\"macOS\"",
				"Sec-Fetch-Dest", "document",
				"Sec-Fetch-Mode", "navigate",
				"Sec-Fetch-Site", "none",
				"Sec-Fetch-User", "?1");
		register("edge-windows", "Edge / Windows", "桌面 Edge 常见请求头",
				"User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1",
				"Sec-Ch-Ua", "\"Microsoft Edge\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
				"Sec-Ch-Ua-Mobile", "?0",
				"Sec-Ch-Ua-Platform", "\"Windows\"",
				"Sec-Fetch-Dest", "document",
				"Sec-Fetch-Mode", "navigate",
				"Sec-Fetch-Site", "none",
				"Sec-Fetch-User", "?1");
		register("firefox-windows", "Firefox / Windows", "桌面 Firefox 常见请求头",
				"User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br, zstd",
				"Upgrade-Insecure-Requests", "1",
				"Sec-Fetch-Dest", "document",
				"Sec-Fetch-Mode", "navigate",
				"Sec-Fetch-Site", "none",
				"Sec-Fetch-User", "?1",
				"Priority", "u=0, i");
		register("safari-mac", "Safari / macOS", "桌面 Safari 常见请求头",
				"User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1");
		register("mobile-android", "Chrome / Android", "移动端 Chrome 常见请求头",
				"User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1",
				"Sec-Ch-Ua", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
				"Sec-Ch-Ua-Mobile", "?1",
				"Sec-Ch-Ua-Platform", "\"Android\"",
				"Sec-Fetch-Dest", "document",
				"Sec-Fetch-Mode", "navigate",
				"Sec-Fetch-Site", "none",
				"Sec-Fetch-User", "?1");
		register("mobile-ios", "Safari / iOS", "移动端 Safari 常见请求头",
				"User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1",
				"Accept", ACCEPT_HTML,
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br",
				"Upgrade-Insecure-Requests", "1");
		register("api-json", "JSON API 客户端", "调用 JSON 接口的常见请求头（JSON API 节点默认套用）",
				"User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
				"Accept", "application/json, text/plain, */*",
				"Accept-Language", ACCEPT_LANG_ZH,
				"Accept-Encoding", "gzip, deflate, br");
		register("curl", "curl", "命令行 curl 风格请求头",
				"User-Agent", "curl/8.7.1",
				"Accept", "*/*");
	}

	/** 全部模板（含 random 说明项，random 无固定 headers）。 */
	public static List<Template> list() {
		List<Template> result = new ArrayList<>(TEMPLATES.values());
		result.add(new Template("random", "随机浏览器模板", "每次请求随机选一套浏览器模板（不含 curl/api-json）", Map.of()));
		result.add(new Template("none", "不套模板", "不添加任何模板请求头", Map.of()));
		return result;
	}

	public static Template get(String id) {
		if (id == null) {
			return null;
		}
		return TEMPLATES.get(id.trim().toLowerCase());
	}

	/**
	 * 按 id 取请求头（拷贝）。空/none/未知 id 返回空 Map；
	 * random 时随机选一套浏览器模板。
	 */
	public static Map<String, String> resolve(String id) {
		if (id == null || id.isBlank() || "none".equalsIgnoreCase(id.trim())) {
			return Map.of();
		}
		if ("random".equalsIgnoreCase(id.trim())) {
			List<Template> browsers = TEMPLATES.values().stream()
					.filter(t -> !"curl".equals(t.id()) && !"api-json".equals(t.id()))
					.toList();
			Template picked = browsers.get(ThreadLocalRandom.current().nextInt(browsers.size()));
			return new LinkedHashMap<>(picked.headers());
		}
		Template template = get(id);
		return template == null ? Map.of() : new LinkedHashMap<>(template.headers());
	}

	public static boolean exists(String id) {
		return id != null && (TEMPLATES.containsKey(id.trim().toLowerCase())
				|| "random".equalsIgnoreCase(id.trim()) || "none".equalsIgnoreCase(id.trim()));
	}
}

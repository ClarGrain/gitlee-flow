package org.gitlee.flow.core.executor.shape;

import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.http.HeaderTemplates;
import org.gitlee.flow.core.io.HttpRequest;
import org.gitlee.flow.core.service.ProxyPoolService;
import org.gitlee.flow.core.service.ProxyPoolService.ProxyEntry;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.stereotype.Component;

/**
 * HTTP 类节点（request / jsonApi）共用逻辑：请求头模板、显式 Header、参数、代理池选择、延迟。
 *
 * 节点属性约定（request 与 jsonApi 一致，root 全局配置同名属性作为默认值）：
 *   header-template  请求头模板 id（见 HeaderTemplates，random=随机浏览器模板）
 *   proxy            单个代理 host:port 或 http://user:pass@host:port；填 none/direct 表示强制直连
 *   proxy-pool       代理列表（每行/逗号/分号一条），按 proxy-strategy 轮换
 *   proxy-strategy   round-robin（默认）/ random
 * 优先级：节点 proxy > 节点 proxy-pool > 全局 proxy-pool > 全局代理池(DB+配置) > 直连。
 * Header 优先级：全局模板 < 节点模板 < 全局显式 Header < 节点显式 Header（后者覆盖同名）。
 */
@Component
public class HttpNodeSupport {

	public static final String HEADER_TEMPLATE = "header-template";
	public static final String PROXY = "proxy";
	public static final String PROXY_POOL = "proxy-pool";
	public static final String PROXY_STRATEGY = "proxy-strategy";
	public static final String HEADER_NAME = "header-name";
	public static final String HEADER_VALUE = "header-value";
	public static final String PARAMETER_NAME = "parameter-name";
	public static final String PARAMETER_VALUE = "parameter-value";
	public static final String SLEEP = "sleep";
	/** 登录态凭据引用（凭据 id 或名称，见凭据库；root 同名属性为默认值） */
	public static final String CREDENTIAL = "credential";
	/** 节点级限速间隔 ms / QPS（与域名限速配置取更严格者） */
	public static final String RATE_INTERVAL_MS = "rate-interval-ms";
	public static final String RATE_QPS = "rate-qps";
	/** =1 时请求前检查 robots.txt 并在日志提示（不拦截） */
	public static final String ROBOTS_CHECK = "robots-check";

	private final ExpressionEngine engine;
	private final ProxyPoolService proxyPoolService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private org.gitlee.flow.core.service.CredentialService credentialService;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private org.gitlee.flow.core.service.DomainRateLimitService rateLimitService;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private org.gitlee.flow.core.service.RobotsService robotsService;

	public HttpNodeSupport(ExpressionEngine engine, ProxyPoolService proxyPoolService) {
		this.engine = engine;
		this.proxyPoolService = proxyPoolService;
	}

	public void sleep(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String sleepCondition = node.getStringJsonValue(SLEEP);
		if (StringUtils.isNotBlank(sleepCondition)) {
			try {
				Object value = engine.execute(sleepCondition, variables);
				if (value != null) {
					Thread.sleep(NumberUtils.toLong(value.toString(), 0L));
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new java.util.concurrent.CancellationException("节点延迟被取消/超时中断");
			} catch (java.util.concurrent.CancellationException e) {
				throw e;
			} catch (Exception e) {
				context.debug("延迟执行出错: {}", e);
			}
		}
	}

	/** 套请求头模板（全局→节点）再套显式 Header（全局→节点）。defaultTemplateId 为节点未配置时的默认模板，可为 null。 */
	public void applyHeaders(HttpRequest request, GitleeNode node, GitleeContext context,
			Map<String, Object> variables, String defaultTemplateId) {
		GitleeNode root = context.getRootNode();
		String rootTemplate = root == null ? null : root.getStringJsonValue(HEADER_TEMPLATE);
		String nodeTemplate = node.getStringJsonValue(HEADER_TEMPLATE);
		applyTemplate(request, rootTemplate, context);
		if (StringUtils.isBlank(nodeTemplate)) {
			applyTemplate(request, defaultTemplateId, context);
		} else {
			applyTemplate(request, nodeTemplate, context);
		}
		if (root != null) {
			applyExplicitHeaders(request, root.getListJsonValue(HEADER_NAME, HEADER_VALUE), context, variables);
		}
		applyExplicitHeaders(request, node.getListJsonValue(HEADER_NAME, HEADER_VALUE), context, variables);
	}

	private void applyTemplate(HttpRequest request, String templateId, GitleeContext context) {
		if (StringUtils.isBlank(templateId)) {
			return;
		}
		if (!HeaderTemplates.exists(templateId)) {
			context.error("请求头模板不存在: {}（可用模板见 /gitlee/header-templates）", templateId);
			return;
		}
		Map<String, String> headers = HeaderTemplates.resolve(templateId);
		headers.forEach(request::header);
		if (!headers.isEmpty()) {
			context.debug("套用请求头模板: {}", templateId);
		}
	}

	private void applyExplicitHeaders(HttpRequest request, List<Map<String, String>> headers,
			GitleeContext context, Map<String, Object> variables) {
		if (headers == null) {
			return;
		}
		for (Map<String, String> nameValue : headers) {
			String headerName = nameValue.get(HEADER_NAME);
			if (StringUtils.isNotBlank(headerName)) {
				try {
					Object value = engine.execute(nameValue.get(HEADER_VALUE), variables);
					context.debug("设置请求Header：{}={}", headerName, value);
					request.header(headerName, value);
				} catch (Exception e) {
					context.error("设置请求Header：{}出错,异常信息：{}", headerName, e);
				}
			}
		}
	}

	public void applyParameters(HttpRequest request, List<Map<String, String>> parameters,
			GitleeContext context, Map<String, Object> variables) {
		if (parameters == null) {
			return;
		}
		for (Map<String, String> nameValue : parameters) {
			String parameterName = nameValue.get(PARAMETER_NAME);
			if (StringUtils.isNotBlank(parameterName)) {
				try {
					Object value = engine.execute(nameValue.get(PARAMETER_VALUE), variables);
					context.debug("设置请求参数：{}={}", parameterName, value);
					request.data(parameterName, value);
				} catch (Exception e) {
					context.error("设置请求参数：{}出错,异常信息：{}", parameterName, e);
				}
			}
		}
	}

	/** 按优先级选代理并设置到请求上；无可用代理则直连。 */
	public void applyProxy(HttpRequest request, GitleeNode node, GitleeContext context,
			Map<String, Object> variables) {
		GitleeNode root = context.getRootNode();
		String strategy = StringUtils.defaultIfBlank(node.getStringJsonValue(PROXY_STRATEGY),
				root == null ? null : root.getStringJsonValue(PROXY_STRATEGY));

		// 1) 节点单个 proxy（兼容旧配置，支持表达式）
		String proxyText = evalText(node.getStringJsonValue(PROXY), context, variables);
		if (StringUtils.isNotBlank(proxyText)) {
			if ("none".equalsIgnoreCase(proxyText.trim()) || "direct".equalsIgnoreCase(proxyText.trim())) {
				context.debug("代理设置为直连（none）");
				return;
			}
			ProxyEntry entry = ProxyPoolService.parse(proxyText);
			if (entry != null) {
				setProxy(request, entry, context, "节点proxy");
				return;
			}
			context.error("代理格式不合法: {}（应为 host:port 或 http://user:pass@host:port）", proxyText);
		}
		// 2) 节点代理池
		String nodePool = evalText(node.getStringJsonValue(PROXY_POOL), context, variables);
		ProxyEntry entry = pickProxy(nodePool, strategy, context);
		if (entry != null) {
			setProxy(request, entry, context, "节点代理池");
			return;
		}
		// 3) 全局(root)代理池
		if (root != null) {
			String rootPool = evalText(root.getStringJsonValue(PROXY_POOL), context, variables);
			entry = pickProxy(rootPool, strategy, context);
			if (entry != null) {
				setProxy(request, entry, context, "全局代理池(root)");
				return;
			}
		}
		// 4) 全局代理池（DB sp_proxy enabled + gitlee.proxy.pool 配置）
		entry = context.isDebugMode() ? firstOrNull(proxyPoolService.globalPool())
				: proxyPoolService.pickGlobal(strategy);
		if (entry != null) {
			setProxy(request, entry, context, "全局代理池(DB/配置)");
		}
	}

	/** 套用登录态凭据（节点 credential > root credential）；凭据不存在/禁用/过期抛错。返回所用凭据引用或 null。 */
	public String applyCredential(HttpRequest request, GitleeNode node, GitleeContext context,
			Map<String, Object> variables) {
		String ref = credentialRef(node, context, variables);
		if (StringUtils.isBlank(ref)) {
			return null;
		}
		if (credentialService == null) {
			throw new IllegalStateException("凭据库服务不可用，无法解析 credential=" + ref);
		}
		Map<String, String> headers = credentialService.resolveHeaders(ref, flowName(context, variables),
				targetUrl(node, context, variables));
		headers.forEach(request::header);
		context.debug("套用登录凭据: {}（{} 个请求头，内容不入日志）", ref, headers.size());
		return ref;
	}

	/** 解析凭据引用并返回请求头（渲染节点用）；无引用返回空 Map。 */
	public Map<String, String> credentialHeaders(GitleeNode node, GitleeContext context,
			Map<String, Object> variables) {
		String ref = credentialRef(node, context, variables);
		if (StringUtils.isBlank(ref)) {
			return Map.of();
		}
		if (credentialService == null) {
			throw new IllegalStateException("凭据库服务不可用，无法解析 credential=" + ref);
		}
		context.debug("套用登录凭据: {}（内容不入日志）", ref);
		return credentialService.resolveHeaders(ref, flowName(context, variables),
				targetUrl(node, context, variables));
	}

	/** 绑定确认用流程名：root flowName 属性（编辑器保存时写入）；无则 null（已绑定凭据将被拒绝）。 */
	private String flowName(GitleeContext context, Map<String, Object> variables) {
		String name = context.getRootNode() == null ? null
				: StringUtils.trimToNull(context.getRootNode().getStringJsonValue("flowName"));
		if (name == null && variables != null && variables.get("flowName") != null) {
			name = StringUtils.trimToNull(String.valueOf(variables.get("flowName")));
		}
		return name;
	}

	/** 绑定确认用目标 URL：请求/JSON 节点 url 属性，渲染节点 render-url 属性（表达式求值）。 */
	private String targetUrl(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String url = evalText(node.getStringJsonValue("url"), context, variables);
		if (StringUtils.isBlank(url)) {
			url = evalText(node.getStringJsonValue("render-url"), context, variables);
		}
		return StringUtils.trimToNull(url);
	}

	/** 公平限速分组：流程名优先，否则本次执行 id（每个执行独立分组，防单流程洪泛饿死其他流程）。 */
	private String flowKey(GitleeContext context) {
		String name = flowName(context, null);
		return name != null ? name : context.getId();
	}

	private String credentialRef(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String ref = evalText(node.getStringJsonValue(CREDENTIAL), context, variables);
		if (StringUtils.isBlank(ref) && context.getRootNode() != null) {
			ref = evalText(context.getRootNode().getStringJsonValue(CREDENTIAL), context, variables);
		}
		return StringUtils.trimToNull(ref);
	}

	/** 按域名限速等待（域名配置 + 节点 rate-interval-ms/rate-qps 取更严格者）；返回等待 ms。 */
	public long awaitRateLimit(String url, GitleeNode node, GitleeContext context) {
		// 调试隔离：不占用/推进正式域名限速状态（lastAt/退避为共享状态）
		if (context.isDebugMode()) {
			return 0;
		}
		if (rateLimitService == null || StringUtils.isBlank(url)) {
			return 0;
		}
		long override = nodeRateOverrideMs(node);
		if (override <= 0 && context.getRootNode() != null) {
			override = nodeRateOverrideMs(context.getRootNode());
		}
		long waited = rateLimitService.acquire(url, override, flowKey(context));
		if (waited > 0) {
			context.debug("域名限速等待 {}ms: {}", waited, url);
		}
		return waited;
	}

	/**
	 * 请求许可（合规三件套）：总量上限计数 + 单域名并发(默认2) + 限速/429退避等待。
	 * 调用方 try-with-resources 包住实际请求，close 释放并发名额。
	 */
	public AutoCloseable acquirePermit(String url, GitleeNode node, GitleeContext context) {
		String maxReq = node.getStringJsonValue("max-requests");
		if (StringUtils.isBlank(maxReq) && context.getRootNode() != null) {
			maxReq = context.getRootNode().getStringJsonValue("max-requests");
		}
		if (StringUtils.isNotBlank(maxReq)) {
			context.setMaxRequests(NumberUtils.toInt(maxReq, context.getMaxRequests()));
		}
		context.incrementRequestCount();
		robotsHint(url, node, context);
		// 调试隔离：只计本 context 请求量，不占正式域名并发名额/限速/429 退避
		if (context.isDebugMode() || rateLimitService == null) {
			return () -> {};
		}
		long override = nodeRateOverrideMs(node);
		if (override <= 0 && context.getRootNode() != null) {
			override = nodeRateOverrideMs(context.getRootNode());
		}
		return rateLimitService.acquirePermit(url, override, flowKey(context));
	}

	/**
	 * 响应后处理：429 降速退避；被动 auth 判定（用了凭据或 auth-check=1 时）命中则告警并抛错停流程。
	 */
	public void afterResponse(String url, int status, Map<String, String> headers, String credentialRef,
			GitleeNode node, GitleeContext context, String body, String finalUrl) {
		// 调试隔离：429 退避/成功清惩罚是共享生产状态，调试响应不得改写
		if (rateLimitService != null && !context.isDebugMode()) {
			if (status == 429) {
				Long retryAfter = null;
				if (headers != null) {
					for (Map.Entry<String, String> e : headers.entrySet()) {
						if ("retry-after".equalsIgnoreCase(e.getKey())) {
							retryAfter = NumberUtils.toLong(e.getValue(), 0L);
							if (retryAfter <= 0) retryAfter = null;
						}
					}
				}
				rateLimitService.onTooManyRequests(url, retryAfter);
				context.info("目标站返回 429，已对该域名降速退避: {}", url);
			} else if (status >= 200 && status < 400) {
				rateLimitService.onSuccess(url);
			}
		}
		String flag = node.getStringJsonValue("auth-check");
		if (StringUtils.isBlank(flag) && context.getRootNode() != null) {
			flag = context.getRootNode().getStringJsonValue("auth-check");
		}
		if (credentialService != null && (StringUtils.isNotBlank(credentialRef) || "1".equals(flag))) {
			String reason = org.gitlee.flow.core.service.CredentialService.detectAuthFailure(status, body, finalUrl);
			if (reason != null) {
				String name = StringUtils.defaultIfBlank(credentialRef, "(未引用凭据)");
				// 调试隔离：只在调试结果里报失效，不写正式告警记录
				if (!context.isDebugMode()) {
					credentialService.recordAuthAlert(name,
							"登录态失效（被动检测）: 凭据 " + name + "，" + reason + "，URL=" + url, "CRITICAL");
				}
				throw new IllegalStateException("登录态失效，已停止流程并告警: " + reason + "（凭据 " + name + "）");
			}
		}
	}

	private long nodeRateOverrideMs(GitleeNode node) {
		long ms = NumberUtils.toLong(node.getStringJsonValue(RATE_INTERVAL_MS), 0L);
		double qps = NumberUtils.toDouble(node.getStringJsonValue(RATE_QPS), 0d);
		if (qps > 0) {
			ms = Math.max(ms, (long) Math.ceil(1000.0 / qps));
		}
		return Math.max(0, ms);
	}

	/** robots.txt 提示（节点/root robots-check=1 时）：只提示不拦截。 */
	public void robotsHint(String url, GitleeNode node, GitleeContext context) {
		if (robotsService == null || StringUtils.isBlank(url)) {
			return;
		}
		String flag = node.getStringJsonValue(ROBOTS_CHECK);
		if (StringUtils.isBlank(flag) && context.getRootNode() != null) {
			flag = context.getRootNode().getStringJsonValue(ROBOTS_CHECK);
		}
		if (!"1".equals(flag)) {
			return;
		}
		try {
			Map<String, Object> r = robotsService.check(url, "*");
			if (Boolean.FALSE.equals(r.get("allowed"))) {
				context.info("robots.txt 提示：{} 禁止抓取（{}），按配置仅提示不拦截", url, r.get("matchedRule"));
			} else {
				context.debug("robots.txt 允许抓取: {}", url);
			}
		} catch (Exception e) {
			context.debug("robots.txt 检查失败（不拦截）: {}", e.getMessage());
		}
	}

	/** 调试隔离：确定性选池首条，不推进正式轮换计数（共享状态） */
	private ProxyEntry pickProxy(String poolText, String strategy, GitleeContext context) {
		if (context.isDebugMode()) {
			return firstOrNull(ProxyPoolService.parseList(poolText));
		}
		return proxyPoolService.pickFromText(poolText, strategy);
	}

	private static ProxyEntry firstOrNull(List<ProxyEntry> pool) {
		return pool == null || pool.isEmpty() ? null : pool.get(0);
	}

	private void setProxy(HttpRequest request, ProxyEntry entry, GitleeContext context, String source) {
		request.proxy(entry.toProxy(), entry.username(), entry.password());
		context.debug("设置代理[{}]：{}", source, entry.display());
	}

	/** 属性值可能是表达式 ${...} 也可能是纯文本：表达式求值失败/结果为空时回退原文。 */
	private String evalText(String raw, GitleeContext context, Map<String, Object> variables) {
		if (StringUtils.isBlank(raw)) {
			return raw;
		}
		if (!raw.contains("${")) {
			return raw;
		}
		try {
			Object value = engine.execute(raw, variables);
			return value == null ? null : value.toString();
		} catch (Exception e) {
			context.debug("代理配置表达式求值失败，使用原文: {}", raw);
			return raw;
		}
	}
}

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

	private final ExpressionEngine engine;
	private final ProxyPoolService proxyPoolService;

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
		ProxyEntry entry = proxyPoolService.pickFromText(nodePool, strategy);
		if (entry != null) {
			setProxy(request, entry, context, "节点代理池");
			return;
		}
		// 3) 全局(root)代理池
		if (root != null) {
			String rootPool = evalText(root.getStringJsonValue(PROXY_POOL), context, variables);
			entry = proxyPoolService.pickFromText(rootPool, strategy);
			if (entry != null) {
				setProxy(request, entry, context, "全局代理池(root)");
				return;
			}
		}
		// 4) 全局代理池（DB sp_proxy enabled + gitlee.proxy.pool 配置）
		entry = proxyPoolService.pickGlobal(strategy);
		if (entry != null) {
			setProxy(request, entry, context, "全局代理池(DB/配置)");
		}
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

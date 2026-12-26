package org.gitlee.flow.core.executor.shape;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.io.HttpRequest;
import org.gitlee.flow.core.io.HttpResponse;
import org.gitlee.flow.core.utils.ExtractUtils;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.io.GitleeResponse;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.Shape;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;

/**
 * JSON API 节点（shape=jsonApi）：请求 JSON 接口并按 JSONPath/字段路径提取字段到变量。
 *
 * 节点属性：
 *   url / method / timeout / sleep / follow-redirect / tls-validate / response-charset 同 request 节点
 *   parameter-name[] / parameter-value[]   查询或表单参数
 *   header-template / header-name[] / header-value[]  请求头（默认套 api-json 模板）
 *   proxy / proxy-pool / proxy-strategy    代理（见 HttpNodeSupport）
 *   body-type        none（默认）/ json（raw JSON 请求体）/ form（参数作表单）
 *   request-body     body-type=json 时的请求体模板（支持 ${} 表达式）
 *   result-variable  解析后 JSON 根对象存入的变量名，默认 json
 *   extract-name[] / extract-path[]  字段提取：变量名 ← JSONPath（如 $.data.items[0].name 或 data.total）
 *   fail-on-http-error  '1'（默认）时 HTTP 状态码 >=400 视为节点失败；'0' 时只存 resp 不抛错
 *
 * 执行后变量：resp（GitleeResponse）、json（或 result-variable 指定名）= 解析后的 JSON 根对象、
 * 以及每个 extract-name 提取到的字段值（路径不存在时为 null）。
 * 响应不是合法 JSON 时节点失败（计入执行历史的失败原因）。
 */
@Component
public class JsonApiExecutor implements ShapeExecutor, Grammerable {

	public static final String URL = "url";
	public static final String REQUEST_METHOD = "method";
	public static final String BODY_TYPE = "body-type";
	public static final String REQUEST_BODY = "request-body";
	public static final String RESULT_VARIABLE = "result-variable";
	public static final String EXTRACT_NAME = "extract-name";
	public static final String EXTRACT_PATH = "extract-path";
	public static final String TIMEOUT = "timeout";
	public static final String RESPONSE_CHARSET = "response-charset";
	public static final String FOLLOW_REDIRECT = "follow-redirect";
	public static final String TLS_VALIDATE = "tls-validate";
	public static final String FAIL_ON_HTTP_ERROR = "fail-on-http-error";

	private final ExpressionEngine engine;
	private final HttpNodeSupport support;

	public JsonApiExecutor(ExpressionEngine engine, HttpNodeSupport support) {
		this.engine = engine;
		this.support = support;
	}

	@Override
	public String supportShape() {
		return "jsonApi";
	}

	@Override
	public Shape shape() {
		Shape shape = new Shape();
		shape.setName("jsonApi");
		shape.setTitle("JSON API");
		shape.setLabel("JSON API");
		// 复用 request 节点图标（32x32 png），前端调色板由 /gitlee/shapes 自动加载，无需改 editor.js
		shape.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
		return shape;
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		support.sleep(node, context, variables);

		String url;
		try {
			url = engine.execute(node.getStringJsonValue(URL), variables).toString();
		} catch (Exception e) {
			context.error("设置请求url出错，异常信息：{}", e);
			ExceptionUtils.wrapAndThrow(e);
			return;
		}
		HttpRequest request = HttpRequest.create();
		request.url(url);
		context.debug("JSON API 请求url:{}", url);

		int timeout = NumberUtils.toInt(node.getStringJsonValue(TIMEOUT), 60000);
		request.timeout(timeout);

		String method = Objects.toString(node.getStringJsonValue(REQUEST_METHOD), "GET");
		if (StringUtils.isBlank(method)) {
			method = "GET";
		}
		request.method(method.toUpperCase());

		request.followRedirect(!"0".equals(node.getStringJsonValue(FOLLOW_REDIRECT)));
		if ("0".equals(node.getStringJsonValue(TLS_VALIDATE))) {
			request.validateTLSCertificates(false);
		}

		// 请求头：默认 api-json 模板，显式 Header 可覆盖
		support.applyHeaders(request, node, context, variables, "api-json");

		GitleeNode root = context.getRootNode();
		String bodyType = StringUtils.defaultIfBlank(node.getStringJsonValue(BODY_TYPE), "none");
		if ("json".equals(bodyType) || "raw".equals(bodyType)) {
			request.contentType("application/json");
			String bodyTemplate = node.getStringJsonValue(REQUEST_BODY);
			if (StringUtils.isNotBlank(bodyTemplate)) {
				try {
					Object body = engine.execute(bodyTemplate, variables);
					request.data(body);
					context.debug("设置JSON请求Body:{}", body);
				} catch (Exception e) {
					context.error("设置JSON请求Body出错:{}", e);
					ExceptionUtils.wrapAndThrow(e);
				}
			}
			// 参数仍可作 query 参数附加（GET 拼 query，POST 由 jsoup 作表单字段时需谨慎，默认只在 GET/DELETE 时附加）
			if ("GET".equalsIgnoreCase(method) || "DELETE".equalsIgnoreCase(method)) {
				if (root != null) {
					support.applyParameters(request,
							root.getListJsonValue(HttpNodeSupport.PARAMETER_NAME, HttpNodeSupport.PARAMETER_VALUE),
							context, variables);
				}
				support.applyParameters(request,
						node.getListJsonValue(HttpNodeSupport.PARAMETER_NAME, HttpNodeSupport.PARAMETER_VALUE),
						context, variables);
			}
		} else {
			// none / form：参数作查询/表单参数
			if (root != null) {
				support.applyParameters(request,
						root.getListJsonValue(HttpNodeSupport.PARAMETER_NAME, HttpNodeSupport.PARAMETER_VALUE),
						context, variables);
			}
			support.applyParameters(request,
					node.getListJsonValue(HttpNodeSupport.PARAMETER_NAME, HttpNodeSupport.PARAMETER_VALUE),
					context, variables);
		}

		support.applyProxy(request, node, context, variables);
		String credentialRef = support.applyCredential(request, node, context, variables);

		HttpResponse response;
		try (AutoCloseable permit = support.acquirePermit(url, node, context)) {
			response = request.execute(context);
			support.afterResponse(url, response.getStatusCode(), response.getHeaders(), credentialRef,
					node, context, response.getHtml(), url);
		} catch (java.util.concurrent.CancellationException e) {
			throw e;
		} catch (IllegalStateException e) {
			throw e;
		} catch (Exception e) {
			context.error("JSON API 请求{}出错,异常信息:{}", url, e);
			throw new IllegalStateException("JSON API 请求失败，url=" + url + "，原因=" + e, e);
		}
		String charset = node.getStringJsonValue(RESPONSE_CHARSET);
		if (StringUtils.isNotBlank(charset)) {
			response.setCharset(charset);
		}
		variables.put("resp", response);
		context.debug("JSON API 响应状态码:{}", response.getStatusCode());

		if (!"0".equals(node.getStringJsonValue(FAIL_ON_HTTP_ERROR)) && response.getStatusCode() >= 400) {
			throw new IllegalStateException("JSON API 请求失败，HTTP " + response.getStatusCode()
					+ "，url=" + url + "，响应摘要=" + StringUtils.abbreviate(response.getHtml(), 500));
		}

		Object json;
		try {
			json = JSON.parse(response.getHtml());
		} catch (Exception e) {
			throw new IllegalStateException("JSON API 响应不是合法JSON，url=" + url
					+ "，响应摘要=" + StringUtils.abbreviate(response.getHtml(), 500), e);
		}
		String resultVariable = StringUtils.defaultIfBlank(node.getStringJsonValue(RESULT_VARIABLE), "json");
		variables.put(resultVariable, json);
		context.debug("JSON根对象已存入变量:{}", resultVariable);

		// JSONPath / 字段提取
		List<Map<String, String>> extracts = node.getListJsonValue(EXTRACT_NAME, EXTRACT_PATH);
		if (extracts != null) {
			for (Map<String, String> item : extracts) {
				String name = item.get(EXTRACT_NAME);
				String path = item.get(EXTRACT_PATH);
				if (StringUtils.isBlank(name) || StringUtils.isBlank(path)) {
					continue;
				}
				Object value = extract(json, path.trim(), context);
				variables.put(name.trim(), value);
				context.debug("提取字段 {} <- {} = {}", name, path, value);
			}
		}
	}

	/** 支持 $.a.b[0].c 与 a.b[0].c 两种写法；路径不存在返回 null。 */
	static Object extract(Object json, String path, GitleeContext context) {
		String jsonPath = path.startsWith("$") ? path : "$." + path;
		try {
			return ExtractUtils.getValueByJsonPath(json, jsonPath);
		} catch (Exception e) {
			if (context != null) {
				context.error("JSONPath提取出错 path={} 异常:{}", path, e);
			}
			return null;
		}
	}

	@Override
	public List<Grammer> grammers() {
		List<Grammer> grammers = Grammer.findGrammers(GitleeResponse.class, "resp", "GitleeResponse", false);
		Grammer resp = new Grammer();
		resp.setFunction("resp");
		resp.setComment("JSON API 抓取结果");
		resp.setOwner("GitleeResponse");
		grammers.add(resp);
		Grammer json = new Grammer();
		json.setFunction("json");
		json.setComment("JSON API 解析后的JSON根对象（可用 json.xxx 取字段）");
		json.setOwner("JsonApi");
		grammers.add(json);
		return grammers;
	}
}

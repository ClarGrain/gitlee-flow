package org.gitlee.flow.core.executor.shape;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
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
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.io.GitleeResponse;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 请求执行器
 * @author Administrator
 *
 */
@Component
public class RequestExecutor implements ShapeExecutor,Grammerable{
	
	public static final String SLEEP = "sleep";
	
	public static final String URL = "url";
	
	public static final String PROXY = "proxy";
	
	public static final String REQUEST_METHOD = "method";
	
	public static final String PARAMETER_NAME = "parameter-name";
	
	public static final String PARAMETER_VALUE = "parameter-value";
	
	public static final String PARAMETER_FORM_NAME = "parameter-form-name";
	
	public static final String PARAMETER_FORM_VALUE = "parameter-form-value";
	
	public static final String PARAMETER_FORM_FILENAME = "parameter-form-filename";
	
	public static final String PARAMETER_FORM_TYPE = "parameter-form-type";
	
	public static final String BODY_TYPE = "body-type";
	
	public static final String BODY_CONTENT_TYPE = "body-content-type";
	
	public static final String REQUEST_BODY = "request-body";
	
	public static final String HEADER_NAME = "header-name";
	
	public static final String HEADER_VALUE = "header-value";
	
	public static final String TIMEOUT = "timeout";
	
	public static final String RESPONSE_CHARSET = "response-charset";
	
	public static final String FOLLOW_REDIRECT = "follow-redirect";
	
	public static final String TLS_VALIDATE = "tls-validate";

	/** 请求头模板 id（见 HeaderTemplates），root 全局同名属性为默认值 */
	public static final String HEADER_TEMPLATE = HttpNodeSupport.HEADER_TEMPLATE;

	/** 代理列表（每行/逗号一条），按 PROXY_STRATEGY 轮换 */
	public static final String PROXY_POOL = HttpNodeSupport.PROXY_POOL;

	public static final String PROXY_STRATEGY = HttpNodeSupport.PROXY_STRATEGY;
	
	@Autowired
	private ExpressionEngine engine;

	@Autowired
	private HttpNodeSupport support;

	@Override
	public String supportShape() {
		return "request";
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String,Object> variables) {
		String sleepCondition = node.getStringJsonValue(SLEEP);
		if(StringUtils.isNotBlank(sleepCondition)){
			try {
				Object value = engine.execute(sleepCondition, variables);
				if(value != null){
					long sleepTime = NumberUtils.toLong(value.toString(), 0L);
					Thread.sleep(sleepTime);
				}
			} catch (InterruptedException e) {
				// 取消/超时中断延迟后不得继续发请求
				Thread.currentThread().interrupt();
				throw new java.util.concurrent.CancellationException("请求节点延迟被取消/超时中断");
			}
		}
		HttpRequest request = HttpRequest.create();
		//设置请求url
		String url = null;
		try {
			url = engine.execute(node.getStringJsonValue(URL), variables).toString();
		} catch (Exception e) {
			context.error("设置请求url出错，异常信息：{}", e);
			ExceptionUtils.wrapAndThrow(e);
		}
		context.debug("设置请求url:{}", url);
		request.url(url);
		//设置请求超时时间
		int timeout = NumberUtils.toInt(node.getStringJsonValue(TIMEOUT), 60000);
		context.debug("设置请求超时时间:{}", timeout);
		request.timeout(timeout);
		
		String method = Objects.toString(node.getStringJsonValue(REQUEST_METHOD), "GET");
		//设置请求方法
		request.method(method);
		context.debug("设置请求方法:{}", method);
		
		//是否跟随重定向
		boolean followRedirects = !"0".equals(node.getStringJsonValue(FOLLOW_REDIRECT));
		request.followRedirect(followRedirects);
		context.debug("设置跟随重定向：{}", followRedirects);
		
		//是否验证TLS证书,默认是验证
		if("0".equals(node.getStringJsonValue(TLS_VALIDATE))){
			request.validateTLSCertificates(false);
			context.debug("设置TLS证书验证：{}", false);
		}
		
		GitleeNode root = context.getRootNode();
		//设置请求header：先套请求头模板（全局→节点），再套显式Header（全局→节点，后者覆盖同名）
		support.applyHeaders(request, node, context, variables, null);
		String bodyType = node.getStringJsonValue(BODY_TYPE);
		List<InputStream> streams = null;
		if("raw".equals(bodyType)){
			String contentType = node.getStringJsonValue(BODY_CONTENT_TYPE);
			request.contentType(contentType);
			try {
				Object requestBody = engine.execute(node.getStringJsonValue(REQUEST_BODY), variables);
				request.data(requestBody);
				context.debug("设置请求Body:{}", requestBody);
			} catch (Exception e) {
				context.debug("设置请求Body出错:{}", e);
			}
		}else if("form-data".equals(bodyType)){
			List<Map<String, String>> formParameters = node.getListJsonValue(PARAMETER_FORM_NAME,PARAMETER_FORM_VALUE,PARAMETER_FORM_TYPE,PARAMETER_FORM_FILENAME);
			streams = setRequestFormParameter(request,formParameters,context,variables);
		}else{
			//设置请求参数
			if (root != null) {
				setRequestParameter(request,root.getListJsonValue(PARAMETER_NAME,PARAMETER_VALUE), context, variables);
			}
			setRequestParameter(request,node.getListJsonValue(PARAMETER_NAME,PARAMETER_VALUE),context,variables);
		}
		//设置代理：节点proxy > 节点代理池 > 全局代理池(root) > 全局代理池(DB/配置)，支持轮换
		support.applyProxy(request, node, context, variables);
		//登录态凭据（credential 属性引用凭据库）+ robots 提示 + 按域名限速等待
		String credentialRef = support.applyCredential(request, node, context, variables);
		try (AutoCloseable permit = support.acquirePermit(url, node, context)) {
			HttpResponse response = request.execute(context);
			support.afterResponse(url, response.getStatusCode(), response.getHeaders(), credentialRef,
					node, context, response.getHtml(), url);
			String charset = node.getStringJsonValue(RESPONSE_CHARSET);
			if(StringUtils.isNotBlank(charset)){
				response.setCharset(charset);
				context.debug("设置response charset:{}",charset);
			}
			//结果存入变量
			variables.put("resp", response);
		} catch (java.util.concurrent.CancellationException e) {
			throw e;
		} catch (IllegalStateException e) {
			throw e;
		} catch (Exception e) {
			context.debug("请求{}出错,异常信息:{}",url,e);
			ExceptionUtils.wrapAndThrow(e);
		} finally{
			if(streams != null){
				for (InputStream is : streams) {
					try {
						is.close();
					} catch (Exception e) {
					}
				}
			}
		}
	}
	
	private List<InputStream> setRequestFormParameter(HttpRequest request,List<Map<String, String>> parameters,GitleeContext context,Map<String,Object> variables){
		List<InputStream> streams = new ArrayList<>();
		if(parameters != null){
			for (Map<String,String> nameValue : parameters) {
				Object value = null;
				String parameterName = nameValue.get(PARAMETER_FORM_NAME);
				if(StringUtils.isNotBlank(parameterName)){
					String parameterValue = nameValue.get(PARAMETER_FORM_VALUE);
					String parameterType = nameValue.get(PARAMETER_FORM_TYPE);
					String parameterFilename = nameValue.get(PARAMETER_FORM_FILENAME);
					boolean hasFile = "file".equals(parameterType);
					try {
						value = engine.execute(parameterValue, variables);
						if(hasFile){
							InputStream stream = null;
							if(value instanceof byte[]){
								stream = new ByteArrayInputStream((byte[]) value);
							}else if(value instanceof String){
								stream = new ByteArrayInputStream(((String)value).getBytes());
							}else if(value instanceof InputStream){
								stream = (InputStream) value;
							}
							if(stream != null){
								streams.add(stream);
								request.data(parameterName, parameterFilename, stream);
								context.debug("设置请求参数：{}={}",parameterName,parameterFilename);
							}else{
								context.debug("设置请求参数：{}失败，无二进制内容",parameterName);
							}
						}else{
							request.data(parameterName, value);
							context.debug("设置请求参数：{}={}",parameterName,value);
						}
						
					} catch (Exception e) {
						context.error("设置请求参数：{}出错,异常信息:{}",parameterName,e);
					}
				}
			}
		}
		return streams;
	}
	
	private void setRequestParameter(HttpRequest request,List<Map<String, String>> parameters,GitleeContext context,Map<String,Object> variables){
		if(parameters != null){
			for (Map<String,String> nameValue : parameters) {
				Object value = null;
				String parameterName = nameValue.get(PARAMETER_NAME);
				if(StringUtils.isNotBlank(parameterName)){
					String parameterValue = nameValue.get(PARAMETER_VALUE);
					try {
						value = engine.execute(parameterValue, variables);
						context.debug("设置请求参数：{}={}",parameterName,value);
					} catch (Exception e) {
						context.error("设置请求参数：{}出错,异常信息：{}",parameterName,e);
					}
					request.data(parameterName, value);
				}
			}
		}
	}
	

	@Override
	public List<Grammer> grammers() {
		List<Grammer> grammers = Grammer.findGrammers(GitleeResponse.class,"resp" , "GitleeResponse", false);
		Grammer grammer = new Grammer();
		grammer.setFunction("resp");
		grammer.setComment("抓取结果");
		grammer.setOwner("GitleeResponse");
		grammers.add(grammer);
		return grammers;
	}
}

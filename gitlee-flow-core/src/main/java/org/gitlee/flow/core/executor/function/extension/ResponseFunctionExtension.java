package org.gitlee.flow.core.executor.function.extension;

import java.util.List;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.gitlee.flow.annotation.Comment;
import org.gitlee.flow.annotation.Example;
import org.gitlee.flow.annotation.Return;
import org.gitlee.flow.core.utils.ExtractUtils;
import org.gitlee.flow.executor.FunctionExtension;
import org.gitlee.flow.io.GitleeResponse;
import org.springframework.stereotype.Component;

@Component
public class ResponseFunctionExtension implements FunctionExtension{

	@Override
	public Class<?> support() {
		return GitleeResponse.class;
	}
	
	@Comment("将请求结果转为Element对象")
	@Example("${resp.element()}")
	public static Element element(GitleeResponse response){
		return Jsoup.parse(response.getHtml());
	}
	
	@Comment("根据xpath在请求结果中查找")
	@Example("${resp.xpath('//title/text()')}")
	@Return({Element.class,String.class})
	public static Object xpath(GitleeResponse response,String xpath){
		return ExtractUtils.getObjectValueByXPath(element(response), xpath);
	}
	
	@Comment("根据xpath在请求结果中查找")
	@Example("${resp.xpaths('//a/@href')}")
	public static List<Object> xpaths(GitleeResponse response,String xpath){
		return ExtractUtils.getObjectValuesByXPath(element(response), xpath);
	}
	
	@Comment("根据正则表达式提取请求结果中的内容")
	@Example("${resp.regx('<title>(.*?)</title>')}")
	public static String regx(GitleeResponse response,String pattern){
		return ExtractUtils.getFirstMatcher(response.getHtml(), pattern, true);
	}
	
	@Comment("根据正则表达式提取请求结果中的内容")
	@Example("${resp.regxs('<h2>(.*?)</h2>')}")
	public static List<String> regxs(GitleeResponse response,String pattern){
		return ExtractUtils.getMatchers(response.getHtml(), pattern, true);
	}
	
	@Comment("根据css选择器提取请求结果")
	@Example("${resp.selector('div > a')}")
	public static Element selector(GitleeResponse response,String selector){
		return ElementFunctionExtension.selector(element(response), selector);
	}
	
	@Comment("根据css选择器提取请求结果")
	@Example("${resp.selectors('div > a')}")
	public static Elements selectors(GitleeResponse response,String selector){
		return ElementFunctionExtension.selectors(element(response), selector);
	}
	
	@Comment("根据jsonpath提取请求结果")
	@Example("${resp.jsonpath('$.code')}")
	public static Object jsonpath(GitleeResponse response,String path){
		return ExtractUtils.getValueByJsonPath(response.getJson(), path);
	}

}

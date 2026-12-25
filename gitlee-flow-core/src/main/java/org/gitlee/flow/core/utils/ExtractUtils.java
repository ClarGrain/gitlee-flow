package org.gitlee.flow.core.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.util.StringUtils;

import com.alibaba.fastjson2.JSONPath;
/**
 * 抽取数据工具类
 * @author jmxd
 *
 */
public class ExtractUtils {
	
	private static Map<String,Pattern> patterns = new HashMap<>();
	
	private static Pattern compile(String regx){
		Pattern pattern = patterns.get(regx);
		if(pattern == null){
			pattern = Pattern.compile(regx,Pattern.DOTALL);
			patterns.put(regx, pattern);
		}
		return pattern;
	}
	
	public static List<String> getMatchers(String content,String regx,boolean isGroup){
		Matcher matcher = compile(regx).matcher(content);
		List<String> results = new ArrayList<>();
		while(matcher.find()){
			String group = isGroup ? matcher.group(1) : matcher.group();
			if(!StringUtils.isEmpty(group)){
				results.add(group);
			}
		}
		return results;
	}
	
	public static String getFirstMatcher(String content,String regx,boolean isGroup){
		Matcher matcher = compile(regx).matcher(content);
		while(matcher.find()){
			String group = isGroup ? matcher.group(1) : matcher.group();
			return group;
		}
		return null;
	}
	
	public static String getHostFromURL(String url){
		return getFirstMatcher(url, "(?<=//|)((\\w)+\\.)+\\w+", false);
	}
	
	public static String getFirstHTMLBySelector(Element element,String selector){
		element = getFirstElement(element,selector);
		return element == null ? null : element.html();
	}
	
	public static String getFirstOuterHTMLBySelector(Element element,String selector){
		element = getFirstElement(element,selector);
		return element == null ? null : element.outerHtml();
	}
	
	public static String getFirstTextBySelector(Element element,String selector){
		element = getFirstElement(element,selector);
		return element == null ? null : element.text();
	}
	
	public static String getFirstAttrBySelector(Element element,String selector,String attr){
		element = getFirstElement(element,selector);
		return element == null ? null : element.attr(attr);
	}
	
	public static Element getFirstElement(Element element,String selector){
		return element.selectFirst(selector);
	}
	
	public static List<Element> getElements(Element element,String selector){
		return element.select(selector);
	}
	
	public static List<String> getHTMLBySelector(Element element,String selector){
		Elements elements = element.select(selector);
		List<String> result = new ArrayList<>();
		for (Element elem : elements) {
			result.add(elem.html());
		}
		return result;
	}
	
	public static List<String> getOuterHTMLBySelector(Element element,String selector){
		Elements elements = element.select(selector);
		List<String> result = new ArrayList<>();
		for (Element elem : elements) {
			result.add(elem.outerHtml());
		}
		return result;
	}
	
	public static List<String> getTextBySelector(Element element,String selector){
		Elements elements = element.select(selector);
		List<String> result = new ArrayList<>();
		for (Element elem : elements) {
			result.add(elem.text());
		}
		return result;
	}
	
	public static List<String> getAttrBySelector(Element element,String selector,String attr){
		Elements elements = element.select(selector);
		List<String> result = new ArrayList<>();
		for (Element elem : elements) {
			result.add(elem.attr(attr));
		}
		return result;
	}
	
	public static Object getValueByJsonPath(Object root,String jsonPath){
		return JSONPath.eval(root, jsonPath);
	}
	

	// JsoupXpath 与 Hibernate 6 的 ANTLR 4.13 不兼容（ATN 版本冲突），改用 JDK XPath
	private static List<Object> evalXPath(Elements elements,String xpath){
		List<Object> result = new ArrayList<>();
		try{
			org.jsoup.nodes.Document doc = elements.isEmpty() ? null : elements.first().ownerDocument();
			if(doc == null){
				doc = new org.jsoup.nodes.Document("");
				for(Element e : elements){ doc.body().appendChild(e.clone()); }
			}
			org.w3c.dom.Document w3c = new org.jsoup.helper.W3CDom().namespaceAware(false).fromJsoup(doc);
			javax.xml.xpath.XPath xp = javax.xml.xpath.XPathFactory.newInstance().newXPath();
			Object nodes = xp.evaluate(xpath, w3c, javax.xml.xpath.XPathConstants.NODESET);
			if(nodes instanceof org.w3c.dom.NodeList){
				org.w3c.dom.NodeList list = (org.w3c.dom.NodeList) nodes;
				for(int i=0;i<list.getLength();i++){
					org.w3c.dom.Node node = list.item(i);
					if(node.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE){
						result.add(org.jsoup.Jsoup.parseBodyFragment(node.getTextContent()).body().text());
					}else{
						result.add(node.getNodeValue());
					}
				}
			}
		}catch(Exception e){
			throw new IllegalArgumentException("XPath 解析失败: " + xpath, e);
		}
		return result;
	}

	public static List<String> getValuesByXPath(Element element,String xpath){
		List<String> result = new ArrayList<>();
		for(Object o : evalXPath(new Elements(element),xpath)){ result.add(String.valueOf(o)); }
		return result;
	}
	
	public static String getValueByXPath(Element element,String xpath){
		List<Object> values = evalXPath(new Elements(element),xpath);
		return values.isEmpty() ? null : String.valueOf(values.get(0));
	}
	
	public static String getElementByXPath(Element element,String xpath){
		return getValueByXPath(element,xpath);
	}
	
	public static Object getObjectValueByXPath(Element element,String xpath){
		return getObjectValueByXPath(new Elements(element),xpath);
	}
	
	public static List<Object> getObjectValuesByXPath(Element element,String xpath){
		return getObjectValuesByXPath(new Elements(element),xpath);
	}
	
	public static Object getObjectValueByXPath(Elements elements,String xpath){
		List<Object> values = evalXPath(elements,xpath);
		return values.isEmpty() ? null : values.get(0);
	}
	
	public static List<Object> getObjectValuesByXPath(Elements elements,String xpath){
		return evalXPath(elements,xpath);
	}
	
	public static boolean isNumber(String str) {  
        return compile("^(\\-|\\+)?\\d+(\\.\\d+)?$").matcher(str).matches();  
	}
	
}

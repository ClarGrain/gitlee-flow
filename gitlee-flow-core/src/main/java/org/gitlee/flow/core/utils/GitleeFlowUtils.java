package org.gitlee.flow.core.utils;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.util.CollectionUtils;

import com.alibaba.fastjson2.JSON;

/**
 * 爬虫流程图工具类
 * @author jmxd
 *
 */
public class GitleeFlowUtils {
	
	/**
	 * 加载流程图
	 * @param xmlString string类型保存的XML流程图
	 * @return GitleeNode 爬虫的开始节点
	 */
	public static GitleeNode loadXMLFromString(String xmlString){
		Document document = Jsoup.parse(xmlString);
		Elements cells = document.getElementsByTag("mxCell");
		Map<String,GitleeNode> nodeMap = new HashMap<>();
		GitleeNode root = null;
		GitleeNode firstNode = null;
		Map<String,Map<String,String>> edgeMap = new HashMap<>();
		for (Element element : cells) {
			Map<String, Object> jsonProperty = getGitleeFlowJsonProperty(element);
			GitleeNode node = new GitleeNode();
			node.setJsonProperty(jsonProperty);
			String nodeId = element.attr("id");
			node.setNodeName(element.attr("value"));
			node.setNodeId(nodeId);
			nodeMap.put(nodeId, node);
			if(element.hasAttr("edge")){	//判断是否是连线
				edgeMap.put(nodeId, Collections.singletonMap(element.attr("source"),element.attr("target")));
			}else if(jsonProperty != null && node.getStringJsonValue("shape") != null){
				if("start".equals(node.getStringJsonValue("shape"))){
					root = node;
				}
			}
			if("0".equals(nodeId)){
				firstNode = node;
			}
		}
		//处理连线
		Set<String> edges = edgeMap.keySet();
		for (String edgeId : edges) {
			Set<Entry<String, String>> entries = edgeMap.get(edgeId).entrySet();
			GitleeNode edgeNode = nodeMap.get(edgeId);
			for (Entry<String, String> edge : entries) {
				GitleeNode sourceNode = nodeMap.get(edge.getKey());
				GitleeNode targetNode = nodeMap.get(edge.getValue());
				//设置流转条件
				targetNode.setCondition(sourceNode.getNodeId(),edgeNode.getStringJsonValue("condition"));
				sourceNode.addNextNode(targetNode);
			}
		}
		firstNode.addNextNode(root);
		return firstNode;
	}
	
	/**
	 * 提取配置的json属性
	 */
	@SuppressWarnings("unchecked")
	private static Map<String,Object> getGitleeFlowJsonProperty(Element element){
		Elements elements = element.getElementsByTag("JsonProperty");
		if(!CollectionUtils.isEmpty(elements)){
			return JSON.parseObject(elements.get(0).html(),Map.class);
		}
		return null;
	}
	
	public static GitleeNode loadXMLFromBytes(byte[] bytes){
		return loadXMLFromString(new String(bytes));
	}
}

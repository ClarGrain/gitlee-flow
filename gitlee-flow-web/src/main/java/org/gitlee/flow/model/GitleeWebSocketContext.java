package org.gitlee.flow.model;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.websocket.Session;

import org.apache.commons.lang3.time.DateFormatUtils;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.context.VariableSnapshot;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.filter.ValueFilter;

/**
 * WebSocket通讯中爬虫的上下文域
 * @author Administrator
 *
 */
public class GitleeWebSocketContext extends GitleeContext {

	private static final long serialVersionUID = -1205530535069540245L;

	private Session session;

	/** Long/BigDecimal/BigInteger 序列化为字符串，避免前端精度丢失（fastjson2 ValueFilter 实现） */
	private static final ValueFilter NUMBER_AS_STRING = (object, name, value) -> {
		if (value instanceof Long || value instanceof BigDecimal || value instanceof BigInteger) {
			return value.toString();
		}
		return value;
	};

	public GitleeWebSocketContext(Session session) {
		super();
		this.session = session;
	}

	@Override
	public void addOutput(GitleeOutput output) {
		super.addOutput(output);
		this.write(new WebSocketEvent<>("output", output));
	}
	/**
	 * 节点实时进度事件：nodeStart/nodeEnd/nodeError，
	 * message={nodeId,nodeName,shape,variables:快照(最多20个,值字符串化截断200,复杂对象跳过/JSON截断)}
	 */
	@Override
	public void nodeEvent(String type, GitleeNode node, Map<String, Object> variables) {
		Map<String, Object> message = new LinkedHashMap<>();
		message.put("nodeId", node == null ? null : node.getNodeId());
		message.put("nodeName", node == null ? null : node.getNodeName());
		message.put("shape", node == null ? null : node.getStringJsonValue("shape"));
		message.put("variables", VariableSnapshot.snapshot(variables));
		write(new WebSocketEvent<>(type, message));
	}

	@Override
	public void log(GitleeLog log) {
		write(new WebSocketEvent<>("log", DateFormatUtils.format(new Date(), "yyyy-MM-dd HH:mm:ss.SSS"), log));
	}

	public <T> void write(WebSocketEvent<T> event){
		synchronized (session) {
			if (session.isOpen()) {
				try {
					session.getBasicRemote().sendText(JSON.toJSONString(event, NUMBER_AS_STRING));
				} catch (IOException | RuntimeException e) {
					//忽略异常（连接已断/序列化失败不影响流程执行）
				}
			}
		}
	}

}

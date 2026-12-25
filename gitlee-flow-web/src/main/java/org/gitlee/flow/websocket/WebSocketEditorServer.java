package org.gitlee.flow.websocket;

import java.util.HashMap;
import java.util.Map;

import jakarta.websocket.OnClose;
import jakarta.websocket.OnMessage;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;

import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.utils.GitleeFlowUtils;
import org.gitlee.flow.model.GitleeWebSocketContext;
import org.gitlee.flow.model.WebSocketEvent;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * WebSocket通讯编辑服务
 * @author Administrator
 *
 */
@ServerEndpoint("/ws")
@Component
public class WebSocketEditorServer {
	
	public static Gitlee gitlee;
	
	private static Map<String,GitleeWebSocketContext> contextMap = new HashMap<>();
	
	@OnMessage
	public void onMessage(String message,Session session){
		JSONObject event = JSON.parseObject(message);
		GitleeWebSocketContext context = contextMap.get(session.getId());
		if(context == null){
			context = new GitleeWebSocketContext(session);
			contextMap.put(session.getId(), context);
		}
		String eventType = event.getString("eventType");
		if("test".equals(eventType)){
			context.setRunning(true);
			final GitleeWebSocketContext gitleeContext = context;
			new Thread(()->{
				String xml = event.getString("message");
				if(xml != null){
					gitlee.runWithTest(GitleeFlowUtils.loadXMLFromString(xml), gitleeContext);
					gitleeContext.write(new WebSocketEvent<>("finish", null));
				}else{
					gitleeContext.write(new WebSocketEvent<>("error", "xml不正确！"));
				}
			}).start();
		}else if("stop".equals(eventType)){
			context.setRunning(false);
		}
	}
	
	@OnClose
	public void onClose(Session session){
		GitleeWebSocketContext context = contextMap.get(session.getId());
		if(context != null){
			context.setRunning(false);
		}
		contextMap.remove(session.getId());
	}

}

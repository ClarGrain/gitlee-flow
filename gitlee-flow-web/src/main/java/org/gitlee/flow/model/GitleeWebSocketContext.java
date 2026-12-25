package org.gitlee.flow.model;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Date;

import jakarta.websocket.Session;

import org.apache.commons.lang3.time.DateFormatUtils;
import org.gitlee.flow.context.GitleeContext;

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
	@Override
	public void log(GitleeLog log) {
		write(new WebSocketEvent<>("log", DateFormatUtils.format(new Date(), "yyyy-MM-dd HH:mm:ss.SSS"), log));
	}

	public <T> void write(WebSocketEvent<T> event){
		synchronized (session) {
			if (session.isOpen()) {
				try {
					session.getBasicRemote().sendText(JSON.toJSONString(event, NUMBER_AS_STRING));
				} catch (IOException e) {
					//忽略异常
				}
			}
		}
	}

}

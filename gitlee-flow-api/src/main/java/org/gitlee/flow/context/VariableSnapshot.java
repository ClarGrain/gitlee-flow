package org.gitlee.flow.context;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.fastjson2.JSON;

/**
 * 变量快照（实时进度事件用，纯逻辑可测试）：最多 20 个变量（按变量名排序取前 20），
 * 值字符串化并截断 200 字符；集合/Map/数组先 JSON 序列化再截断，序列化失败跳过；
 * 其它复杂对象（如响应对象）直接跳过，避免大对象/副作用 toString 拖慢执行。
 */
public final class VariableSnapshot {

	public static final int MAX_VARIABLES = 20;
	public static final int MAX_VALUE_LENGTH = 200;

	private VariableSnapshot() {
	}

	public static Map<String, String> snapshot(Map<String, Object> variables) {
		Map<String, String> result = new LinkedHashMap<>();
		if (variables == null || variables.isEmpty()) {
			return result;
		}
		List<String> keys = new ArrayList<>();
		for (String key : variables.keySet()) {
			if (key != null) {
				keys.add(key);
			}
		}
		keys.sort(String::compareTo);
		for (String key : keys) {
			if (result.size() >= MAX_VARIABLES) {
				break;
			}
			Object value = variables.get(key);
			if (value == null) {
				result.put(key, null);
				continue;
			}
			String text = stringify(value);
			if (text != null) {
				result.put(key, truncate(text));
			}
		}
		return result;
	}

	/** 简单类型直接字符串化；集合/Map/数组 JSON 序列化；复杂对象返回 null 表示跳过 */
	static String stringify(Object value) {
		if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean
				|| value instanceof Character || value instanceof Date || value instanceof Enum) {
			try {
				return String.valueOf(value);
			} catch (Exception e) {
				return null;
			}
		}
		if (value instanceof Collection || value instanceof Map || value.getClass().isArray()) {
			try {
				return JSON.toJSONString(value);
			} catch (Exception e) {
				return null;
			}
		}
		return null;
	}

	static String truncate(String value) {
		if (value == null) {
			return null;
		}
		return value.length() <= MAX_VALUE_LENGTH ? value : value.substring(0, MAX_VALUE_LENGTH);
	}
}

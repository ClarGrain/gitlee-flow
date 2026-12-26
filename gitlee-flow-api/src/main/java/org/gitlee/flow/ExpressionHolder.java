package org.gitlee.flow;

import java.util.Map;

/**
 * 表达式求值线程上下文：变量表 + 调试隔离标记。
 * 调试标记供无 context 入参的表达式函数（如 file.write）判断是否只模拟不落盘；
 * 执行引擎在每个节点线程上设置，remove() 一并清理防线程池复用串扰。
 */
public class ExpressionHolder {

	private static final ThreadLocal<Map<String, Object>> variables = new ThreadLocal<>();
	private static final ThreadLocal<Boolean> debugMode = new ThreadLocal<>();

	public static void setVariables(Map<String, Object> variable) {
		variables.set(variable);
	}

	public static Object get(String key) {
		Map<String, Object> variable = variables.get();
		return variable != null ? variable.get(key) : null;
	}

	public static void setDebugMode(boolean debug) {
		if (debug) {
			debugMode.set(Boolean.TRUE);
		} else {
			debugMode.remove();
		}
	}

	public static boolean isDebugMode() {
		return Boolean.TRUE.equals(debugMode.get());
	}

	public static void remove() {
		variables.remove();
		debugMode.remove();
	}
}

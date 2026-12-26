package org.gitlee.flow;

import java.util.List;
import java.util.Map;

public interface ExpressionEngine {
	
	public Object execute(String expression,Map<String,Object> variables);

	/** 已注册的表达式函数前缀（含 SPI 插件），供 /gitlee/plugins 展示 */
	default List<String> functionPrefixes(){
		return List.of();
	}

}

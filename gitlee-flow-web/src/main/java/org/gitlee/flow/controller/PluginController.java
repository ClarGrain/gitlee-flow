package org.gitlee.flow.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件清单接口：
 * GET /gitlee/plugins -> JsonBean{functions:[表达式函数prefix...], shapes:[节点shape...]}
 * 含 Spring bean 与 ServiceLoader(SPI) 插件合并后的全部注册项（均排序）。
 * 插件开发：在插件 jar 的 META-INF/services/ 下声明
 * org.gitlee.flow.executor.FunctionExecutor / ShapeExecutor / FunctionExtension 实现类。
 */
@RestController
@RequestMapping("/gitlee")
public class PluginController {

	private final Gitlee gitlee;
	private final ExpressionEngine expressionEngine;

	public PluginController(Gitlee gitlee, ExpressionEngine expressionEngine) {
		this.gitlee = gitlee;
		this.expressionEngine = expressionEngine;
	}

	@GetMapping("/plugins")
	public JsonBean<Map<String, Object>> plugins() {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("functions", expressionEngine.functionPrefixes());
		data.put("shapes", gitlee.shapeNames());
		return new JsonBean<>(data);
	}
}

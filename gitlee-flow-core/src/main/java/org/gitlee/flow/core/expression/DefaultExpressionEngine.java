package org.gitlee.flow.core.expression;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PostConstruct;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.core.expression.interpreter.Reflection;
import org.gitlee.flow.core.plugin.PluginLoader;
import org.gitlee.flow.executor.FunctionExecutor;
import org.gitlee.flow.executor.FunctionExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 表达式引擎：Spring bean 的函数/扩展 + ServiceLoader(SPI) 插件合并，
 * 同 prefix / 同 support 类型时 Spring 优先，插件不覆盖。插件加载失败只告警。
 */
@Component
public class DefaultExpressionEngine implements ExpressionEngine{

	@Autowired
	private List<FunctionExecutor> functionExecutors;

	@Autowired
	private List<FunctionExtension> functionExtensions;

	/** 合并后的函数执行器（Spring + SPI 插件） */
	private List<FunctionExecutor> mergedFunctionExecutors = List.of();

	@PostConstruct
	private void init(){
		Map<String, FunctionExecutor> functions = PluginLoader.mergeByKey(
				functionExecutors, PluginLoader.load(FunctionExecutor.class),
				FunctionExecutor::getFunctionPrefix);
		this.mergedFunctionExecutors = new ArrayList<>(functions.values());

		Map<String, FunctionExtension> extensions = PluginLoader.mergeByKey(
				functionExtensions, PluginLoader.load(FunctionExtension.class),
				extension -> extension.support() == null ? null : extension.support().getName());
		for (FunctionExtension extension : extensions.values()) {
			Reflection.getInstance().registerExtensionClass(extension.support(), extension.getClass());
		}
	}

	@Override
	public Object execute(String expression, Map<String, Object> variables) {
		if(StringUtils.isBlank(expression)){
			return expression;
		}
		ExpressionTemplateContext context = new ExpressionTemplateContext(variables);
		List<FunctionExecutor> executors = mergedFunctionExecutors.isEmpty()
				? functionExecutors : mergedFunctionExecutors;
		for (FunctionExecutor executor : executors) {
			context.set(executor.getFunctionPrefix(), executor);
		}
		Object value = ExpressionTemplate.create(expression).render(context);
		return value;
	}

	@Override
	public List<String> functionPrefixes() {
		List<FunctionExecutor> executors = mergedFunctionExecutors.isEmpty()
				? (functionExecutors == null ? List.of() : functionExecutors)
				: mergedFunctionExecutors;
		List<String> prefixes = new ArrayList<>();
		for (FunctionExecutor executor : executors) {
			String prefix = executor.getFunctionPrefix();
			if (StringUtils.isNotBlank(prefix) && !prefixes.contains(prefix)) {
				prefixes.add(prefix);
			}
		}
		Collections.sort(prefixes);
		return prefixes;
	}

}

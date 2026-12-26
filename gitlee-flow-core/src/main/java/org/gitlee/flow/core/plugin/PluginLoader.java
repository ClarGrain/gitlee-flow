package org.gitlee.flow.core.plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 插件加载（JDK ServiceLoader / SPI）：第三方 jar 只要在
 * META-INF/services/&lt;接口全名&gt; 中声明实现类（公开无参构造）并放入 classpath，
 * 即可扩展 FunctionExecutor（表达式函数）、ShapeExecutor（节点）、FunctionExtension（类型扩展方法）。
 * 与 Spring bean 合并时 Spring 优先：同 key（函数 prefix / 节点 shape / 扩展 support 类型）
 * 的 SPI 实现不覆盖已有 bean。加载失败只告警，不阻断启动。
 */
public final class PluginLoader {

	private static final Logger log = LoggerFactory.getLogger(PluginLoader.class);

	private PluginLoader() {
	}

	/** 加载某接口的全部 SPI 实现；单个/整体失败只告警，返回已成功加载的部分 */
	public static <T> List<T> load(Class<T> type) {
		List<T> result = new ArrayList<>();
		try {
			for (T provider : ServiceLoader.load(type)) {
				if (provider != null) {
					result.add(provider);
				}
			}
		} catch (Throwable e) {
			log.warn("插件加载失败（已忽略）type={}: {}", type.getName(), e.getMessage());
		}
		if (!result.isEmpty()) {
			log.info("插件加载 type={} 共 {} 个: {}", type.getSimpleName(), result.size(),
					result.stream().map(p -> p.getClass().getName()).toList());
		}
		return result;
	}

	/**
	 * 合并 Spring bean 与 SPI 插件：先放 Spring（优先），SPI 只补充 key 未被占用的；
	 * key 为 null/空白的条目跳过。返回 key -> 实现（保持插入顺序）。
	 */
	public static <T> Map<String, T> mergeByKey(List<T> springBeans, List<T> spiPlugins,
			Function<T, String> keyFn) {
		Map<String, T> merged = new LinkedHashMap<>();
		if (springBeans != null) {
			for (T bean : springBeans) {
				putIfAbsent(merged, bean, keyFn);
			}
		}
		if (spiPlugins != null) {
			for (T plugin : spiPlugins) {
				putIfAbsent(merged, plugin, keyFn);
			}
		}
		return merged;
	}

	private static <T> void putIfAbsent(Map<String, T> merged, T item, Function<T, String> keyFn) {
		if (item == null) {
			return;
		}
		String key;
		try {
			key = keyFn.apply(item);
		} catch (Exception e) {
			log.warn("插件 key 获取失败（已跳过）{}: {}", item.getClass().getName(), e.getMessage());
			return;
		}
		if (key == null || key.isBlank()) {
			return;
		}
		merged.putIfAbsent(key, item);
	}
}

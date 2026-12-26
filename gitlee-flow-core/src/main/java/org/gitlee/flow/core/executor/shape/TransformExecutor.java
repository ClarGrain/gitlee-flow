package org.gitlee.flow.core.executor.shape;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.Shape;
import org.springframework.stereotype.Component;

/**
 * 数据清洗节点（shape=transform）：对集合/单值逐行应用清洗操作，结果写入目标变量。
 *
 * 节点属性：
 *   transform-source     表达式，求值为集合/数组或单值，如 ${items}
 *   transform-operations 多行操作，逐行应用（空行与 # 开头行忽略），支持：
 *                        trim / upper / lower（字符串元素）/ distinct / filterNotBlank /
 *                        filterNotNull / sort / sortDesc / reverse / limit:N / skip:N
 *   transform-target     目标变量名，默认 transform-result（同时写 transformResult 别名）
 */
@Component
public class TransformExecutor implements ShapeExecutor, Grammerable {

	public static final String SOURCE = "transform-source";
	public static final String OPERATIONS = "transform-operations";
	public static final String TARGET = "transform-target";
	public static final String DEFAULT_TARGET = "transform-result";

	private final ExpressionEngine engine;

	public TransformExecutor(ExpressionEngine engine) {
		this.engine = engine;
	}

	@Override
	public String supportShape() {
		return "transform";
	}

	@Override
	public Shape shape() {
		Shape shape = new Shape();
		shape.setName("transform");
		shape.setTitle("数据清洗");
		shape.setLabel("数据清洗");
		shape.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
		return shape;
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String sourceExpr = node.getStringJsonValue(SOURCE);
		if (StringUtils.isBlank(sourceExpr)) {
			throw new IllegalArgumentException("数据清洗节点未配置 transform-source");
		}
		Object source = engine.execute(sourceExpr, variables);
		List<String> operations = parseOperations(node.getStringJsonValue(OPERATIONS));
		Object result = transform(source, operations);
		String target = StringUtils.defaultIfBlank(node.getStringJsonValue(TARGET), DEFAULT_TARGET).trim();
		variables.put(target, result);
		variables.put("transformResult", result);
		context.debug("数据清洗 {} -> {}，操作={}，结果={}", sourceExpr, target, operations, result);
	}

	/** 多行操作文本 -> 操作列表（去空行/注释行）。 */
	public static List<String> parseOperations(String text) {
		List<String> operations = new ArrayList<>();
		if (StringUtils.isBlank(text)) {
			return operations;
		}
		for (String line : text.split("\\R")) {
			String op = line.trim();
			if (!op.isEmpty() && !op.startsWith("#")) {
				operations.add(op);
			}
		}
		return operations;
	}

	/**
	 * 核心清洗逻辑（无 Spring 依赖，可单测）。
	 * 集合/数组 -> 返回新 List；单值 -> 应用 trim/upper/lower/filterNotBlank/filterNotNull，
	 * 集合类操作（distinct/sort/reverse/limit/skip）对单值无效果但仍校验合法性。
	 * 未知操作抛 IllegalArgumentException。
	 */
	public static Object transform(Object source, List<String> operations) {
		List<String> ops = operations == null ? List.of() : operations;
		if (source instanceof Collection<?> || (source != null && source.getClass().isArray())) {
			List<Object> list = toList(source);
			for (String op : ops) {
				list = applyToList(list, op);
			}
			return list;
		}
		Object value = source;
		for (String op : ops) {
			value = applyToScalar(value, op);
		}
		return value;
	}

	static List<Object> toList(Object source) {
		List<Object> list = new ArrayList<>();
		if (source instanceof Collection<?> collection) {
			list.addAll(collection);
		} else if (source != null && source.getClass().isArray()) {
			int length = Array.getLength(source);
			for (int i = 0; i < length; i++) {
				list.add(Array.get(source, i));
			}
		}
		return list;
	}

	private static List<Object> applyToList(List<Object> list, String op) {
		String[] parts = op.split(":", 2);
		String name = parts[0].trim();
		switch (name) {
			case "trim":
				return mapStrings(list, String::trim);
			case "upper":
				return mapStrings(list, String::toUpperCase);
			case "lower":
				return mapStrings(list, String::toLowerCase);
			case "distinct":
				return new ArrayList<>(new LinkedHashSet<>(list));
			case "filterNotBlank":
				list.removeIf(v -> v == null || (v instanceof String s && s.isBlank()));
				return list;
			case "filterNotNull":
				list.removeIf(Objects::isNull);
				return list;
			case "sort":
				list.sort(comparator());
				return list;
			case "sortDesc":
				list.sort(comparator().reversed());
				return list;
			case "reverse":
				Collections.reverse(list);
				return list;
			case "limit": {
				int n = parseCount(op, parts);
				return new ArrayList<>(list.subList(0, Math.min(n, list.size())));
			}
			case "skip": {
				int n = parseCount(op, parts);
				return new ArrayList<>(list.subList(Math.min(n, list.size()), list.size()));
			}
			default:
				throw new IllegalArgumentException("数据清洗不支持的操作: " + op);
		}
	}

	private static Object applyToScalar(Object value, String op) {
		String[] parts = op.split(":", 2);
		String name = parts[0].trim();
		switch (name) {
			case "trim":
				return value instanceof String s ? s.trim() : value;
			case "upper":
				return value instanceof String s ? s.toUpperCase() : value;
			case "lower":
				return value instanceof String s ? s.toLowerCase() : value;
			case "filterNotBlank":
				return (value instanceof String s && s.isBlank()) ? null : value;
			case "filterNotNull":
			case "distinct":
			case "sort":
			case "sortDesc":
			case "reverse":
				return value;
			case "limit":
			case "skip":
				parseCount(op, parts); // 仅校验参数合法
				return value;
			default:
				throw new IllegalArgumentException("数据清洗不支持的操作: " + op);
		}
	}

	private static List<Object> mapStrings(List<Object> list, java.util.function.Function<String, String> fn) {
		List<Object> result = new ArrayList<>(list.size());
		for (Object v : list) {
			result.add(v instanceof String s ? fn.apply(s) : v);
		}
		return result;
	}

	/** 自然序比较：null 在前；同为 Number 按数值；同为 Comparable 按自然序；其余按字符串。 */
	static Comparator<Object> comparator() {
		return (a, b) -> {
			if (a == b) {
				return 0;
			}
			if (a == null) {
				return -1;
			}
			if (b == null) {
				return 1;
			}
			if (a instanceof Number na && b instanceof Number nb) {
				return Double.compare(na.doubleValue(), nb.doubleValue());
			}
			if (a instanceof Comparable<?> && a.getClass().isInstance(b)) {
				@SuppressWarnings({ "unchecked", "rawtypes" })
				int cmp = ((Comparable) a).compareTo(b);
				return cmp;
			}
			return String.valueOf(a).compareTo(String.valueOf(b));
		};
	}

	private static int parseCount(String op, String[] parts) {
		if (parts.length < 2 || StringUtils.isBlank(parts[1])) {
			throw new IllegalArgumentException("数据清洗操作缺少数量参数（应为 " + parts[0].trim() + ":N）: " + op);
		}
		try {
			int n = Integer.parseInt(parts[1].trim());
			if (n < 0) {
				throw new IllegalArgumentException("数据清洗操作数量不能为负: " + op);
			}
			return n;
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("数据清洗操作数量不是整数: " + op, e);
		}
	}

	@Override
	public List<Grammer> grammers() {
		Grammer grammer = new Grammer();
		grammer.setFunction("transformResult");
		grammer.setComment("数据清洗节点的结果（与 transform-target 指定变量相同）");
		grammer.setOwner("Transform");
		return List.of(grammer);
	}
}

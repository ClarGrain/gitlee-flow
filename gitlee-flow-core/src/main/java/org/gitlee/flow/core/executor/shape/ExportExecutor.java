package org.gitlee.flow.core.executor.shape;

import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.Shape;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;

/**
 * 文件导出节点（shape=export）：把集合数据写成 CSV / JSON 文件。
 *
 * 节点属性：
 *   export-source   表达式，求值为集合/数组（元素为 Map 或标量），如 ${items}
 *   export-format   csv（默认）/ json
 *   export-path     表达式，求值为目标文件路径（父目录自动创建）
 *   export-encoding 文件编码，默认 UTF-8
 *
 * CSV：Map 元素以全部键的并集（按首次出现顺序）为表头，缺失键为空；
 *      标量元素单列 value；字段含逗号/引号/换行时按 RFC 4180 转义，
 *      以 = + - @ \t \r 开头的单元格加单引号前缀防公式注入。
 * 执行后变量：export-result（同时写 exportResult 别名）= 导出文件绝对路径。
 */
@Component
public class ExportExecutor implements ShapeExecutor, Grammerable {

	public static final String SOURCE = "export-source";
	public static final String FORMAT = "export-format";
	public static final String PATH = "export-path";
	public static final String ENCODING = "export-encoding";
	public static final String RESULT_VARIABLE = "export-result";

	private final ExpressionEngine engine;

	public ExportExecutor(ExpressionEngine engine) {
		this.engine = engine;
	}

	@Override
	public String supportShape() {
		return "export";
	}

	@Override
	public Shape shape() {
		Shape shape = new Shape();
		shape.setName("export");
		shape.setTitle("文件导出");
		shape.setLabel("文件导出");
		shape.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
		return shape;
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String sourceExpr = node.getStringJsonValue(SOURCE);
		if (StringUtils.isBlank(sourceExpr)) {
			throw new IllegalArgumentException("文件导出节点未配置 export-source");
		}
		String pathExpr = node.getStringJsonValue(PATH);
		if (StringUtils.isBlank(pathExpr)) {
			throw new IllegalArgumentException("文件导出节点未配置 export-path");
		}
		Object source = engine.execute(sourceExpr, variables);
		List<Object> rows = toRows(source);
		String format = StringUtils.defaultIfBlank(node.getStringJsonValue(FORMAT), "csv").trim().toLowerCase();
		Object pathValue = engine.execute(pathExpr, variables);
		if (pathValue == null || StringUtils.isBlank(pathValue.toString())) {
			throw new IllegalArgumentException("文件导出节点 export-path 求值为空: " + pathExpr);
		}
		String encoding = StringUtils.defaultIfBlank(node.getStringJsonValue(ENCODING), "UTF-8").trim();
		Charset charset;
		try {
			charset = Charset.forName(encoding);
		} catch (Exception e) {
			throw new IllegalArgumentException("文件导出节点 export-encoding 不合法: " + encoding, e);
		}
		Path target = Path.of(pathValue.toString().trim());
		String content = switch (format) {
			case "csv" -> toCsv(rows);
			case "json" -> toJson(rows);
			default -> throw new IllegalArgumentException(
					"文件导出节点 export-format 只支持 csv/json，当前: " + format);
		};
		try {
			Path parent = target.toAbsolutePath().getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.writeString(target, content, charset);
		} catch (IOException e) {
			throw new IllegalStateException("文件导出失败，path=" + target + "，原因=" + e, e);
		}
		String resultPath = target.toAbsolutePath().toString();
		variables.put(RESULT_VARIABLE, resultPath);
		variables.put("exportResult", resultPath);
		context.debug("文件导出完成 {} 行 -> {}（{}，{}）", rows.size(), resultPath, format, encoding);
	}

	/** 集合/数组 -> 行列表；单值包装为一行；null -> 空列表。 */
	public static List<Object> toRows(Object source) {
		List<Object> rows = new ArrayList<>();
		if (source == null) {
			return rows;
		}
		if (source instanceof Collection<?> collection) {
			rows.addAll(collection);
		} else if (source.getClass().isArray()) {
			int length = Array.getLength(source);
			for (int i = 0; i < length; i++) {
				rows.add(Array.get(source, i));
			}
		} else {
			rows.add(source);
		}
		return rows;
	}

	/** 行列表 -> CSV 文本（含表头，行尾 \r\n）。无数据时只有表头 value。 */
	public static String toCsv(List<?> rows) {
		List<String> headers = headers(rows);
		StringBuilder sb = new StringBuilder();
		appendCsvLine(sb, headers);
		for (Object row : rows) {
			List<String> cells = new ArrayList<>(headers.size());
			for (String header : headers) {
				Object value;
				if (row instanceof Map<?, ?> map) {
					value = map.get(header);
				} else {
					value = "value".equals(header) ? row : null;
				}
				cells.add(cellText(value));
			}
			appendCsvLine(sb, cells);
		}
		return sb.toString();
	}

	static List<String> headers(List<?> rows) {
		Set<String> headers = new LinkedHashSet<>();
		boolean hasScalar = false;
		for (Object row : rows) {
			if (row instanceof Map<?, ?> map) {
				for (Object key : map.keySet()) {
					headers.add(String.valueOf(key));
				}
			} else {
				hasScalar = true;
			}
		}
		if (hasScalar || headers.isEmpty()) {
			headers.add("value");
		}
		return new ArrayList<>(headers);
	}

	private static void appendCsvLine(StringBuilder sb, List<String> cells) {
		for (int i = 0; i < cells.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(escapeCsv(cells.get(i)));
		}
		sb.append("\r\n");
	}

	/**
	 * CSV 单元格转义，两层防护（表头与数据行共用此入口）：
	 * 1) 公式注入：单元格以 = + - @ \t \r 开头（或前导空格后紧跟这些字符，电子表格会
	 *    忽略前导空格再解析公式）时加单引号前缀，使其按文本显示而非公式执行；
	 * 2) RFC 4180：含逗号/引号/换行/回车时用双引号包裹，内部引号双写。
	 * 前缀先加、再做 RFC 4180 判断，保证如 "=a,b" 输出为 "'=a,b"（带引号包裹）。
	 */
	public static String escapeCsv(String value) {
		if (value == null) {
			return "";
		}
		String cell = isFormulaLike(value) ? "'" + value : value;
		if (cell.contains(",") || cell.contains("\"") || cell.contains("\n") || cell.contains("\r")) {
			return "\"" + cell.replace("\"", "\"\"") + "\"";
		}
		return cell;
	}

	/** 首字符（跳过前导空格）为公式触发字符 = + - @ \t \r 时视为公式注入风险。 */
	static boolean isFormulaLike(String value) {
		int i = 0;
		while (i < value.length() && value.charAt(i) == ' ') {
			i++;
		}
		if (i >= value.length()) {
			return false;
		}
		char first = value.charAt(i);
		return first == '=' || first == '+' || first == '-' || first == '@'
				|| first == '\t' || first == '\r';
	}

	static String cellText(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof Map<?, ?> || value instanceof Collection<?>
				|| value.getClass().isArray()) {
			return JSON.toJSONString(value);
		}
		return String.valueOf(value);
	}

	public static String toJson(List<?> rows) {
		return JSON.toJSONString(rows, JSONWriter.Feature.PrettyFormat);
	}

	@Override
	public List<Grammer> grammers() {
		Grammer grammer = new Grammer();
		grammer.setFunction("exportResult");
		grammer.setComment("文件导出节点导出的文件绝对路径");
		grammer.setOwner("Export");
		return List.of(grammer);
	}

	// 保留 UTF-8 常量引用，避免未用 import 警告并标明默认编码
	static final Charset DEFAULT_CHARSET = StandardCharsets.UTF_8;
}

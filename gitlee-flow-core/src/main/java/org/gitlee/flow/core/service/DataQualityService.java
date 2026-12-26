package org.gitlee.flow.core.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.gitlee.flow.model.GitleeOutput;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/**
 * 输出数据质量计算（纯逻辑，可独立测试）：把一次执行的 outputs 汇总为 JSON：
 * {rowCount, fieldCount, duplicateRate(0~1),
 *  fields:[{name, emptyRate(0~1), distinctCount, topValues:[{value,count}] 最多5}]}
 *
 * 约定：
 * - 一行 = 一个 GitleeOutput；字段 = 各行 outputNames 的并集（按首次出现顺序），最多 50 个，
 *   fieldCount 为 fields 数组长度（即截断后的字段数）。
 * - 空值 = null 或空白字符串；某行缺失该字段也算空。emptyRate = 空值行数 / rowCount。
 * - distinctCount / topValues 只统计非空值（按字符串化后的值计数，值截断 100 字符）。
 * - duplicateRate = 1 - 不重复行数 / rowCount（整行字段值签名相同算重复）；无输出时 rowCount=0、duplicateRate=0。
 */
@Service
public class DataQualityService {

	static final int MAX_FIELDS = 50;
	static final int MAX_TOP_VALUES = 5;
	static final int MAX_VALUE_LENGTH = 100;

	public String analyzeToJson(List<GitleeOutput> outputs) {
		return analyze(outputs).toJSONString();
	}

	public JSONObject analyze(List<GitleeOutput> outputs) {
		List<GitleeOutput> rows = outputs == null ? List.of() : outputs;
		int rowCount = rows.size();

		// 字段并集（首次出现顺序，上限 50）
		Set<String> fieldSet = new LinkedHashSet<>();
		for (GitleeOutput row : rows) {
			if (row == null || row.getOutputNames() == null) {
				continue;
			}
			for (String name : row.getOutputNames()) {
				if (name != null && fieldSet.size() < MAX_FIELDS) {
					fieldSet.add(name);
				}
			}
		}
		List<String> fields = new ArrayList<>(fieldSet);

		// 每行转 name->value（同行重名字段取第一个）
		List<Map<String, Object>> rowMaps = new ArrayList<>(rowCount);
		for (GitleeOutput row : rows) {
			Map<String, Object> map = new HashMap<>();
			if (row != null && row.getOutputNames() != null && row.getValues() != null) {
				int size = Math.min(row.getOutputNames().size(), row.getValues().size());
				for (int i = 0; i < size; i++) {
					map.putIfAbsent(row.getOutputNames().get(i), row.getValues().get(i));
				}
			}
			rowMaps.add(map);
		}

		// 重复率：整行签名（字段顺序固定，值字符串化截断后拼接）
		Set<String> signatures = new LinkedHashSet<>();
		for (Map<String, Object> rowMap : rowMaps) {
			StringBuilder signature = new StringBuilder();
			for (String field : fields) {
				signature.append(stringValue(rowMap.get(field))).append('\u0001');
			}
			signatures.add(signature.toString());
		}
		double duplicateRate = rowCount == 0 ? 0
				: round4(1.0 - (double) signatures.size() / rowCount);

		JSONArray fieldArray = new JSONArray();
		for (String field : fields) {
			long emptyCount = 0;
			Map<String, Long> valueCounts = new LinkedHashMap<>();
			for (Map<String, Object> rowMap : rowMaps) {
				Object value = rowMap.get(field);
				if (isEmpty(value)) {
					emptyCount++;
				} else {
					valueCounts.merge(truncate(stringValue(value)), 1L, Long::sum);
				}
			}
			List<Map.Entry<String, Long>> top = new ArrayList<>(valueCounts.entrySet());
			top.sort(Comparator
					.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
					.thenComparing(Map.Entry::getKey));
			JSONArray topValues = new JSONArray();
			for (int i = 0; i < Math.min(MAX_TOP_VALUES, top.size()); i++) {
				JSONObject item = new JSONObject();
				item.put("value", top.get(i).getKey());
				item.put("count", top.get(i).getValue());
				topValues.add(item);
			}
			JSONObject fieldJson = new JSONObject();
			fieldJson.put("name", field);
			fieldJson.put("emptyRate", rowCount == 0 ? 0 : round4((double) emptyCount / rowCount));
			fieldJson.put("distinctCount", valueCounts.size());
			fieldJson.put("topValues", topValues);
			fieldArray.add(fieldJson);
		}

		JSONObject result = new JSONObject();
		result.put("rowCount", rowCount);
		result.put("fieldCount", fields.size());
		result.put("duplicateRate", duplicateRate);
		result.put("fields", fieldArray);
		return result;
	}

	static boolean isEmpty(Object value) {
		return value == null || (value instanceof CharSequence text && text.toString().isBlank());
	}

	/** 值字符串化：null -> ""；复杂对象 toString 兜底（异常时返回类名），不抛异常 */
	static String stringValue(Object value) {
		if (value == null) {
			return "";
		}
		try {
			return String.valueOf(value);
		} catch (Exception e) {
			return value.getClass().getName();
		}
	}

	static String truncate(String value) {
		if (value == null) {
			return "";
		}
		return value.length() <= MAX_VALUE_LENGTH ? value : value.substring(0, MAX_VALUE_LENGTH);
	}

	static double round4(double value) {
		return Math.round(value * 10000) / 10000.0;
	}
}

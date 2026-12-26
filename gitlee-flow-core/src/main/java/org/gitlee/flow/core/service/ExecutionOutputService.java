package org.gitlee.flow.core.service;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.executor.shape.ExportExecutor;
import org.gitlee.flow.core.model.ExecutionOutput;
import org.gitlee.flow.core.repository.ExecutionOutputRepository;
import org.gitlee.flow.model.GitleeOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.alibaba.fastjson2.JSON;

/**
 * 执行输出落库与数据出口查询：每次执行的输出行逐行保存（上限可配），
 * 按流程/执行记录查 JSON、导出 CSV（复用 ExportExecutor 的 CSV 生成）。
 * 落库失败只告警，不影响流程执行结果。
 */
@Service
public class ExecutionOutputService {

	private static final Logger log = LoggerFactory.getLogger(ExecutionOutputService.class);

	private final ExecutionOutputRepository repository;

	/** 单次执行最多落库输出行数，超出截断（防超大输出打爆库） */
	@Value("${gitlee.output.persist-max-rows:10000}")
	private int persistMaxRows;

	public ExecutionOutputService(ExecutionOutputRepository repository) {
		this.repository = repository;
	}

	@Transactional
	public void saveOutputs(String executionId, String flowId, List<GitleeOutput> outputs) {
		if (executionId == null || outputs == null || outputs.isEmpty()) {
			return;
		}
		try {
			int max = persistMaxRows > 0 ? persistMaxRows : 10000;
			List<ExecutionOutput> rows = new ArrayList<>();
			Date now = new Date();
			int index = 0;
			for (GitleeOutput output : outputs) {
				if (index >= max) {
					log.warn("执行 {} 输出超过落库上限 {} 行，超出部分不落库", executionId, max);
					break;
				}
				ExecutionOutput row = new ExecutionOutput();
				row.setId(UUID.randomUUID().toString().replace("-", ""));
				row.setExecutionId(executionId);
				row.setFlowId(flowId);
				row.setNodeId(output.getNodeId());
				row.setNodeName(StringUtils.abbreviate(output.getNodeName(), 128));
				row.setRowIndex(index);
				row.setIdempotencyKey(executionId + ":" + index);
				index++;
				row.setDataJson(JSON.toJSONString(rowData(output)));
				row.setCreateDate(now);
				rows.add(row);
			}
			// 幂等写入：同 execution 重复保存先删后写，idempotency_key 唯一索引兜底
			repository.deleteByExecutionId(executionId);
			repository.saveAll(rows);
		} catch (Exception e) {
			log.warn("执行输出落库失败，不影响流程执行: {}", e.getMessage());
		}
	}

	/** 输出行 -> 字段名/值 Map（值 sanitize 后可 JSON 序列化） */
	public static Map<String, Object> rowData(GitleeOutput output) {
		Map<String, Object> data = new LinkedHashMap<>();
		if (output == null) {
			return data;
		}
		List<String> names = output.getOutputNames();
		List<Object> values = output.getValues();
		for (int i = 0; i < names.size(); i++) {
			Object value = i < values.size() ? values.get(i) : null;
			data.put(names.get(i), VariableCodec.sanitize(value, 0));
		}
		return data;
	}

	/** 分页查询输出行数据（JSON 出口）：rows 为字段 Map 列表 */
	public Map<String, Object> query(String executionId, String flowId, int page, int size) {
		return query(executionId, flowId, page, size, null, null);
	}

	/**
	 * 查询输出行：limit 上限 500；cursor 为不透明游标（上一页 nextCursor，内部为偏移）优先于 page；
	 * since 为增量水位（毫秒时间戳，只返回该时间后落库的行），返回 nextWatermark 供下次增量拉取。
	 */
	public Map<String, Object> query(String executionId, String flowId, int page, int size,
			String cursor, Long since) {
		int limit = Math.min(500, Math.max(1, size));
		int offset = decodeCursor(cursor);
		int effectivePage = offset >= 0 ? offset / limit : Math.max(0, page - 1);
		java.util.Date sinceDate = since == null || since <= 0 ? null : new java.util.Date(since);
		Page<ExecutionOutput> result = repository.searchSince(blankToNull(executionId), blankToNull(flowId),
				sinceDate, PageRequest.of(effectivePage, limit));
		List<Map<String, Object>> rows = new ArrayList<>();
		for (ExecutionOutput row : result.getContent()) {
			rows.add(parseRow(row));
		}
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("executionId", blankToNull(executionId));
		data.put("flowId", blankToNull(flowId));
		data.put("total", result.getTotalElements());
		data.put("page", effectivePage + 1);
		data.put("limit", limit);
		data.put("rows", rows);
		int nextOffset = (effectivePage + 1) * limit;
		data.put("nextCursor", nextOffset < result.getTotalElements() ? encodeCursor(nextOffset) : null);
		long watermark = since == null ? 0 : since;
		for (ExecutionOutput row : result.getContent()) {
			if (row.getCreateDate() != null) {
				watermark = Math.max(watermark, row.getCreateDate().getTime());
			}
		}
		data.put("nextWatermark", watermark == 0 ? null : watermark + 1);
		return data;
	}

	/** 全部匹配行导出 CSV（上限 10000 行，复用导出节点 CSV 生成） */
	public String exportCsv(String executionId, String flowId) {
		Page<ExecutionOutput> result = repository.search(blankToNull(executionId), blankToNull(flowId),
				PageRequest.of(0, 10000));
		List<Object> rows = new ArrayList<>();
		for (ExecutionOutput row : result.getContent()) {
			rows.add(parseRow(row));
		}
		return ExportExecutor.toCsv(rows);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> parseRow(ExecutionOutput row) {
		if (StringUtils.isBlank(row.getDataJson())) {
			return new LinkedHashMap<>();
		}
		try {
			Map<String, Object> parsed = JSON.parseObject(row.getDataJson(), Map.class);
			return parsed == null ? new LinkedHashMap<>() : parsed;
		} catch (Exception e) {
			Map<String, Object> fallback = new LinkedHashMap<>();
			fallback.put("value", row.getDataJson());
			return fallback;
		}
	}

	/** JSONL 出口：每行一个 JSON 对象（大数据流式友好），上限 10000 行 */
	public String exportJsonl(String executionId, String flowId) {
		Page<ExecutionOutput> result = repository.search(blankToNull(executionId), blankToNull(flowId),
				PageRequest.of(0, 10000));
		StringBuilder sb = new StringBuilder();
		for (ExecutionOutput row : result.getContent()) {
			sb.append(JSON.toJSONString(parseRow(row))).append("\n");
		}
		return sb.toString();
	}

	public int count(String executionId, String flowId) {
		Page<ExecutionOutput> result = repository.search(blankToNull(executionId), blankToNull(flowId),
				PageRequest.of(0, 1));
		return (int) result.getTotalElements();
	}

	static String encodeCursor(int offset) {
		return java.util.Base64.getUrlEncoder().withoutPadding()
				.encodeToString(String.valueOf(offset).getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	static int decodeCursor(String cursor) {
		if (cursor == null || cursor.isBlank()) return -1;
		try {
			return Integer.parseInt(new String(java.util.Base64.getUrlDecoder().decode(cursor),
					java.nio.charset.StandardCharsets.UTF_8));
		} catch (Exception e) {
			return -1;
		}
	}

	private static String blankToNull(String value) {
		return StringUtils.isBlank(value) ? null : value.trim();
	}
}

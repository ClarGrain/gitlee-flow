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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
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

	/** 自引用代理：让 saveOutputs 的 try/catch 包住事务提交（提交异常不绕过 catch 外抛） */
	@Autowired(required = false)
	@Lazy
	private ExecutionOutputService self;

	/**
	 * 保存执行输出，返回是否成功落库（调用方据此决定去重标记是否 flush）。
	 * 任何异常（包括事务提交时抛出的）都在此捕获告警、不向调用方传播；
	 * 无输出视为成功（无可落库），无 executionId 且有输出视为未落库。
	 */
	public boolean saveOutputs(String executionId, String flowId, List<GitleeOutput> outputs) {
		if (outputs == null || outputs.isEmpty()) {
			return true;
		}
		if (executionId == null) {
			log.warn("执行输出未落库：executionId 为空，{} 行输出仅保留在内存", outputs.size());
			return false;
		}
		try {
			if (self != null) {
				self.saveOutputsInTx(executionId, flowId, outputs);
			} else {
				saveOutputsInTx(executionId, flowId, outputs);
			}
			return true;
		} catch (Exception e) {
			log.warn("执行输出落库失败，不影响流程执行: {}", e.getMessage());
			return false;
		}
	}

	@Transactional
	public void saveOutputsInTx(String executionId, String flowId, List<GitleeOutput> outputs) {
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
		// 幂等写入：同 execution 重复保存先 bulk delete（立即执行 DELETE）
		// 再 insert 并 flush，idempotency_key 不与待删旧行撞唯一索引；
		// flush 使写入异常在事务内暴露、由 saveOutputs 捕获，不拖到提交时外抛
		repository.deleteByExecutionId(executionId);
		repository.saveAll(rows);
		repository.flush();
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
	 * 查询输出行（增量出口协议）：
	 * limit 上限 500；since 为增量水位（毫秒，只返回 createDate >= since 的行）；
	 * 首次请求（无 cursor）以开始时刻冻结快照上界 until，只返回 [since, until) 窗口内的行，
	 * until 编码进 nextCursor 跨页不变——导出期间并发写入的行（createDate >= until）
	 * 不进本次结果、也不会被水位越过，下一轮 since=nextWatermark 必能拉到；
	 * cursor 为不透明键集游标（上一页 nextCursor，编码 until 与最后一行排序键
	 * createDate+rowIndex+id，id 为唯一 tiebreaker），优先于 page；
	 * nextWatermark 只在最后一页（nextCursor 为 null）推进到 until，
	 * 中间页返回原 since 不推进，避免只拉一页就跳过窗口内剩余行。
	 * 正确用法：带 since 首拉 -> 沿 nextCursor 拉完 -> 用末页 nextWatermark 作下次 since。
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> query(String executionId, String flowId, int page, int size,
			String cursor, Long since) {
		return query(executionId, flowId, page, size, cursor, since, System.currentTimeMillis());
	}

	/** startMillis 为导出开始时刻（测试可注入）；带 cursor 时上界以游标内冻结值为准，忽略 startMillis。 */
	Map<String, Object> query(String executionId, String flowId, int page, int size,
			String cursor, Long since, long startMillis) {
		int limit = Math.min(500, Math.max(1, size));
		Cursor cur = decodeCursor(cursor);
		Long effectiveSince = normalizeSince(since);
		long until = cur != null ? cur.until()
				: Math.max(snapshotUntil(startMillis), effectiveSince == null ? 0 : effectiveSince);
		Date sinceDate = effectiveSince == null ? null : new Date(effectiveSince);
		Date untilDate = new Date(until);
		String exec = blankToNull(executionId);
		String flow = blankToNull(flowId);
		long total = repository.countWindow(exec, flow, sinceDate, untilDate);
		List<ExecutionOutput> fetched;
		boolean hasNext;
		long seenBefore;
		if (cur != null) {
			// 多取一行判断是否还有下一页，不依赖 total（并发下 total 与内容可能不一致）
			fetched = repository.searchWindow(exec, flow, sinceDate, untilDate,
					new Date(cur.createMillis()), cur.rowIndex(), cur.id(), PageRequest.of(0, limit + 1));
			hasNext = fetched.size() > limit;
			if (hasNext) {
				fetched = fetched.subList(0, limit);
			}
			seenBefore = cur.seen();
		} else {
			int effectivePage = Math.max(0, page - 1);
			fetched = repository.searchWindow(exec, flow, sinceDate, untilDate,
					null, 0, null, PageRequest.of(effectivePage, limit));
			seenBefore = (long) effectivePage * limit;
			hasNext = seenBefore + fetched.size() < total;
		}
		hasNext = hasNext && !fetched.isEmpty();
		List<Map<String, Object>> rows = new ArrayList<>();
		for (ExecutionOutput row : fetched) {
			rows.add(parseRow(row));
		}
		long seenAfter = seenBefore + fetched.size();
		String nextCursor = null;
		if (hasNext) {
			ExecutionOutput last = fetched.get(fetched.size() - 1);
			nextCursor = encodeCursor(new Cursor(until, last.getCreateDate().getTime(),
					last.getRowIndex() == null ? 0 : last.getRowIndex(), seenAfter, last.getId()));
		}
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("executionId", exec);
		data.put("flowId", flow);
		data.put("total", total);
		data.put("page", (int) (seenBefore / limit) + 1);
		data.put("limit", limit);
		data.put("rows", rows);
		data.put("nextCursor", nextCursor);
		data.put("snapshotUntil", until);
		// 水位只推进到快照上界，且只在拉完窗口后推进；中间页保持原水位
		data.put("nextWatermark", hasNext ? effectiveSince : until);
		return data;
	}

	/**
	 * 快照上界：开始时刻向下对齐到整秒。create_date 为 datetime（秒精度），
	 * 同一秒内写入的行落库后 createDate 都是该秒整点；上界不对齐整秒时，
	 * 导出开始后同秒写入的行 createDate 可能 < 上界而被误纳入/被水位越过而漏掉。
	 * 对齐后当前秒的行整体留到下一轮增量，延迟不足 1 秒但不漏。
	 */
	static long snapshotUntil(long startMillis) {
		return Math.floorDiv(startMillis, 1000L) * 1000L;
	}

	/**
	 * since 向下对齐整秒：兼容旧水位（本页最大 createDate+1，非整秒），
	 * 对齐后至多重复拉取该秒的行（at-least-once），不会漏掉同秒未拉完的行。
	 */
	static Long normalizeSince(Long since) {
		if (since == null || since <= 0) {
			return null;
		}
		return Math.floorDiv(since, 1000L) * 1000L;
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

	/**
	 * 键集游标：until 为冻结的快照上界，createMillis/rowIndex/id 为上一页最后一行的
	 * 完整排序键（id 唯一 tiebreaker），seen 为已返回行数（仅供 page 展示）。
	 */
	record Cursor(long until, long createMillis, int rowIndex, long seen, String id) {
	}

	static String encodeCursor(Cursor cursor) {
		String payload = "v2|" + cursor.until() + "|" + cursor.createMillis() + "|" + cursor.rowIndex()
				+ "|" + cursor.seen() + "|" + cursor.id();
		return java.util.Base64.getUrlEncoder().withoutPadding()
				.encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	/** 解析游标；空/损坏/旧版偏移游标返回 null，调用方按首拉处理（至多重复，不漏行）。 */
	static Cursor decodeCursor(String cursor) {
		if (cursor == null || cursor.isBlank()) {
			return null;
		}
		try {
			String payload = new String(java.util.Base64.getUrlDecoder().decode(cursor),
					java.nio.charset.StandardCharsets.UTF_8);
			String[] parts = payload.split("\\|", -1);
			if (parts.length != 6 || !"v2".equals(parts[0])) {
				return null;
			}
			long until = Long.parseLong(parts[1]);
			long createMillis = Long.parseLong(parts[2]);
			int rowIndex = Integer.parseInt(parts[3]);
			long seen = Long.parseLong(parts[4]);
			String id = parts[5];
			if (until <= 0 || createMillis < 0 || createMillis >= until || rowIndex < 0 || seen < 0
					|| !id.matches("[A-Za-z0-9_-]{1,64}")) {
				return null;
			}
			return new Cursor(until, createMillis, rowIndex, seen, id);
		} catch (Exception e) {
			return null;
		}
	}

	private static String blankToNull(String value) {
		return StringUtils.isBlank(value) ? null : value.trim();
	}
}

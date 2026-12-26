package org.gitlee.flow.core.service;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.gitlee.flow.core.model.ExecutionOutput;
import org.gitlee.flow.core.repository.ExecutionOutputRepository;
import org.springframework.data.domain.Pageable;

/**
 * 增量导出协议测试：快照上界冻结、水位只在末页推进到上界、键集游标
 * (createDate,rowIndex,id) 同秒多执行分页不重不漏、并发写入留到下一轮。
 * 仓储用动态代理假实现，按 ExecutionOutputRepository 的 JPQL 语义
 * （窗口 [since,until)、键集谓词、排序 createDate/rowIndex/id）过滤内存行；
 * JPQL 本身需真实 DB 集成验证，此处验证服务层协议。
 */
public class IncrementalExportTest {

	/** 整秒对齐的基准时刻 */
	static final long T0 = 1_700_000_000_000L;

	public static void main(String[] args) {
		sameSecondPagingAndWatermark();
		concurrentWritesNextRound();
		oldWatermarkNormalized();
		futureSinceNoBackward();
		pageModeThenCursor();
		cursorValidation();
		System.out.println("IncrementalExportTest: all passed");
	}

	/** 5 行同一 createDate、rowIndex 跨执行重复：旧排序/偏移+水位+1 会漏行，新协议全量有序。 */
	static void sameSecondPagingAndWatermark() {
		List<ExecutionOutput> store = sameSecondRows();
		ExecutionOutputService service = new ExecutionOutputService(fakeRepository(store));
		long start = T0 + 10_400; // 上界对齐整秒 -> T0+10_000
		Map<String, Object> p1 = service.query(null, "flow1", 1, 2, null, T0, start);
		assertEquals(List.of("a", "b"), values(p1), "page1 values");
		assertEquals(5L, p1.get("total"), "total");
		assertEquals(T0 + 10_000, p1.get("snapshotUntil"), "snapshot until floored to second");
		assertEquals(T0, p1.get("nextWatermark"), "watermark not advanced mid-paging");
		if (p1.get("nextCursor") == null) throw new AssertionError("page1 nextCursor null");

		// 后续页即使开始时刻晚很多，上界仍以游标冻结值为准
		Map<String, Object> p2 = service.query(null, "flow1", 1, 2,
				(String) p1.get("nextCursor"), T0, T0 + 999_000);
		assertEquals(List.of("c", "d"), values(p2), "page2 values");
		assertEquals(T0 + 10_000, p2.get("snapshotUntil"), "until frozen in cursor");
		assertEquals(T0, p2.get("nextWatermark"), "watermark still not advanced");

		Map<String, Object> p3 = service.query(null, "flow1", 1, 2,
				(String) p2.get("nextCursor"), T0, T0 + 999_000);
		assertEquals(List.of("e"), values(p3), "page3 values");
		assertEquals(null, p3.get("nextCursor"), "last page no cursor");
		assertEquals(T0 + 10_000, p3.get("nextWatermark"), "watermark advances to until on last page");
	}

	/** 导出期间并发写入（createDate >= until，含与开始同秒）不进本次、下一轮必拉到。 */
	static void concurrentWritesNextRound() {
		List<ExecutionOutput> store = sameSecondRows();
		ExecutionOutputService service = new ExecutionOutputService(fakeRepository(store));
		Map<String, Object> p1 = service.query(null, "flow1", 1, 2, null, T0, T0 + 10_400);
		// 并发写入：f 与导出开始同秒（落库 createDate=T0+10_000=until），g 更晚
		store.add(row("f", "exec9", 0, T0 + 10_000));
		store.add(row("g", "exec9", 1, T0 + 20_000));
		Map<String, Object> p2 = service.query(null, "flow1", 1, 2,
				(String) p1.get("nextCursor"), T0, T0 + 15_000);
		Map<String, Object> p3 = service.query(null, "flow1", 1, 2,
				(String) p2.get("nextCursor"), T0, T0 + 15_000);
		List<String> all = new ArrayList<>();
		all.addAll(values(p1));
		all.addAll(values(p2));
		all.addAll(values(p3));
		assertEquals(List.of("a", "b", "c", "d", "e"), all, "concurrent rows excluded from snapshot");
		long watermark = (Long) p3.get("nextWatermark");
		assertEquals(T0 + 10_000, watermark, "watermark == until, not beyond concurrent rows");

		Map<String, Object> next = service.query(null, "flow1", 1, 10, null, watermark, T0 + 30_400);
		assertEquals(List.of("f", "g"), values(next), "concurrent rows picked up next round");
		assertEquals(T0 + 30_000, next.get("nextWatermark"), "next round watermark");
	}

	/** 旧水位（最大 createDate+1，非整秒）向下对齐：重复拉同秒行而非漏行。 */
	static void oldWatermarkNormalized() {
		ExecutionOutputService service = new ExecutionOutputService(fakeRepository(sameSecondRows()));
		Map<String, Object> p1 = service.query(null, "flow1", 1, 2, null, T0 + 1, T0 + 10_400);
		assertEquals(List.of("a", "b"), values(p1), "old watermark still returns same-second rows");
		assertEquals(T0, p1.get("nextWatermark"), "normalized since echoed mid-paging");
		assertEquals(T0, ExecutionOutputService.normalizeSince(T0 + 999), "normalizeSince floors");
		assertEquals(null, ExecutionOutputService.normalizeSince(null), "normalizeSince null");
		assertEquals(null, ExecutionOutputService.normalizeSince(0L), "normalizeSince zero");
		assertEquals(T0, ExecutionOutputService.snapshotUntil(T0 + 999), "snapshotUntil floors");
	}

	/** since 在未来：空结果、水位不倒退。 */
	static void futureSinceNoBackward() {
		ExecutionOutputService service = new ExecutionOutputService(fakeRepository(sameSecondRows()));
		Map<String, Object> result = service.query(null, "flow1", 1, 10, null, T0 + 500_000, T0 + 10_400);
		assertEquals(List.of(), values(result), "future since empty");
		assertEquals(0L, result.get("total"), "future since total");
		assertEquals(null, result.get("nextCursor"), "future since no cursor");
		assertEquals(T0 + 500_000, result.get("nextWatermark"), "watermark not moved backward");
	}

	/** page 模式仍可用，且其 nextCursor 可继续键集分页。 */
	static void pageModeThenCursor() {
		ExecutionOutputService service = new ExecutionOutputService(fakeRepository(sameSecondRows()));
		Map<String, Object> p2 = service.query(null, "flow1", 2, 2, null, T0, T0 + 10_400);
		assertEquals(List.of("c", "d"), values(p2), "page mode page2");
		assertEquals(2, p2.get("page"), "page number");
		Map<String, Object> p3 = service.query(null, "flow1", 1, 2,
				(String) p2.get("nextCursor"), T0, T0 + 999_000);
		assertEquals(List.of("e"), values(p3), "cursor continues after page mode");
		assertEquals(3, p3.get("page"), "page number from cursor seen");
	}

	static void cursorValidation() {
		var cursor = new ExecutionOutputService.Cursor(T0 + 10_000, T0, 1, 4, "abc123");
		assertEquals(cursor, ExecutionOutputService.decodeCursor(ExecutionOutputService.encodeCursor(cursor)),
				"cursor roundtrip encodes until+createDate+rowIndex+id");
		assertEquals(null, ExecutionOutputService.decodeCursor(null), "null cursor");
		assertEquals(null, ExecutionOutputService.decodeCursor("not-a-cursor!!"), "garbage cursor");
		// 旧版偏移游标 base64("500") 不再识别，按首拉处理（重复而非漏行）
		assertEquals(null, ExecutionOutputService.decodeCursor("NTAw"), "legacy offset cursor rejected");
		// createDate >= until 的伪造游标拒绝
		var forged = new ExecutionOutputService.Cursor(T0, T0, 0, 0, "abc123");
		assertEquals(null, ExecutionOutputService.decodeCursor(ExecutionOutputService.encodeCursor(forged)),
				"forged cursor rejected");
	}

	/** 三个执行同一秒落库，rowIndex 重复，id 乱序：全序应为 a,b,c（idx0 按 id）后 d,e（idx1）。 */
	static List<ExecutionOutput> sameSecondRows() {
		List<ExecutionOutput> store = new ArrayList<>();
		store.add(row("b", "exec1", 0, T0));
		store.add(row("d", "exec1", 1, T0));
		store.add(row("a", "exec2", 0, T0));
		store.add(row("e", "exec2", 1, T0));
		store.add(row("c", "exec3", 0, T0));
		return store;
	}

	static ExecutionOutput row(String id, String executionId, int rowIndex, long createMillis) {
		ExecutionOutput row = new ExecutionOutput();
		row.setId(id);
		row.setExecutionId(executionId);
		row.setFlowId("flow1");
		row.setRowIndex(rowIndex);
		row.setCreateDate(new Date(createMillis));
		row.setDataJson("{\"v\":\"" + id + "\"}");
		return row;
	}

	@SuppressWarnings("unchecked")
	static List<String> values(Map<String, Object> result) {
		List<String> values = new ArrayList<>();
		for (Map<String, Object> row : (List<Map<String, Object>>) result.get("rows")) {
			values.add((String) row.get("v"));
		}
		return values;
	}

	/** 按仓储 JPQL 语义实现的假仓储（窗口/键集/排序/分页）。 */
	static ExecutionOutputRepository fakeRepository(List<ExecutionOutput> store) {
		Comparator<ExecutionOutput> order = Comparator
				.comparing(ExecutionOutput::getCreateDate)
				.thenComparingInt(r -> r.getRowIndex() == null ? 0 : r.getRowIndex())
				.thenComparing(ExecutionOutput::getId);
		return (ExecutionOutputRepository) Proxy.newProxyInstance(
				IncrementalExportTest.class.getClassLoader(),
				new Class<?>[] { ExecutionOutputRepository.class },
				(proxy, method, args) -> {
					switch (method.getName()) {
						case "searchWindow" -> {
							List<ExecutionOutput> matched = window(store, args);
							Date cursorDate = (Date) args[4];
							if (cursorDate != null) {
								int cursorRowIndex = (Integer) args[5];
								String cursorId = (String) args[6];
								matched.removeIf(r -> {
									int byDate = r.getCreateDate().compareTo(cursorDate);
									if (byDate != 0) return byDate < 0;
									int byIndex = Integer.compare(
											r.getRowIndex() == null ? 0 : r.getRowIndex(), cursorRowIndex);
									if (byIndex != 0) return byIndex < 0;
									return r.getId().compareTo(cursorId) <= 0;
								});
							}
							matched.sort(order);
							Pageable pageable = (Pageable) args[7];
							int from = (int) Math.min(pageable.getOffset(), matched.size());
							int to = Math.min(from + pageable.getPageSize(), matched.size());
							return new ArrayList<>(matched.subList(from, to));
						}
						case "countWindow" -> {
							return (long) window(store, args).size();
						}
						case "toString" -> {
							return "fakeRepository";
						}
						default -> throw new UnsupportedOperationException(method.getName());
					}
				});
	}

	static List<ExecutionOutput> window(List<ExecutionOutput> store, Object[] args) {
		String executionId = (String) args[0];
		String flowId = (String) args[1];
		Date since = (Date) args[2];
		Date until = (Date) args[3];
		List<ExecutionOutput> matched = new ArrayList<>();
		for (ExecutionOutput row : store) {
			if (executionId != null && !executionId.equals(row.getExecutionId())) continue;
			if (flowId != null && !flowId.equals(row.getFlowId())) continue;
			if (since != null && row.getCreateDate().before(since)) continue;
			if (!row.getCreateDate().before(until)) continue;
			matched.add(row);
		}
		return matched;
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
		}
	}
}

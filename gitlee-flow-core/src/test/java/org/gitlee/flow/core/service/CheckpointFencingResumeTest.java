package org.gitlee.flow.core.service;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.gitlee.flow.core.repository.ExecutionCheckpointRepository;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 组2审查修复测试（main+断言，无 JUnit 时可直接跑）：
 * 租约 fencing token CAS（抢占/续期/释放/写 checkpoint，旧持有者不能写）、
 * restart_node 续爬下游去重（失败队列最小根 + 已完成下游跳过集）、
 * itemKey URL 规范化与旧 hash 兼容。
 * repository 用动态代理按 JPQL 的 CAS 条件模拟数据库单条 UPDATE 语义；
 * JPQL 本身靠编译与代码审查保证，真实 DB 集成不在本测试范围。
 */
public class CheckpointFencingResumeTest {
	public static void main(String[] args) throws Exception {
		fencing();
		resumeDedupHelpers();
		urlNormalization();
		dedupServiceLegacyAndRace();
		System.out.println("CheckpointFencingResumeTest: all passed");
	}

	/* ---------- 租约 fencing ---------- */

	/** 模拟 sp_execution_checkpoint 单行 + repository CAS UPDATE 语义 */
	static class FakeCheckpointDb implements InvocationHandler {
		final ExecutionCheckpoint row = new ExecutionCheckpoint();
		boolean sabotageNextAcquire; // 模拟抢占瞬间版本被并发改动

		FakeCheckpointDb() {
			row.setId("cp1");
			row.setStatus(ExecutionCheckpoint.STATUS_READY);
			row.setLeaseVersion(0L);
		}

		ExecutionCheckpointRepository repository() {
			return (ExecutionCheckpointRepository) Proxy.newProxyInstance(
					getClass().getClassLoader(),
					new Class<?>[] { ExecutionCheckpointRepository.class }, this);
		}

		long version() {
			return row.getLeaseVersion() == null ? 0L : row.getLeaseVersion();
		}

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) {
			switch (method.getName()) {
			case "findById":
				return Optional.of(row);
			case "casAcquireLease": {
				String owner = (String) args[1];
				long expected = (Long) args[2];
				Date now = (Date) args[3];
				Date until = (Date) args[4];
				if (sabotageNextAcquire) {
					sabotageNextAcquire = false;
					row.setLeaseVersion(version() + 1); // 并发事务先改了版本
					return 0;
				}
				boolean free = row.getLeaseUntil() == null || !row.getLeaseUntil().after(now)
						|| owner.equals(row.getLeaseOwner());
				if (!ExecutionCheckpoint.STATUS_READY.equals(row.getStatus())
						|| version() != expected || !free) {
					return 0;
				}
				row.setLeaseOwner(owner);
				row.setLeaseUntil(until);
				row.setLeaseVersion(version() + 1);
				return 1;
			}
			case "casRenewLease": {
				if (!owns((String) args[1], (Long) args[2])) return 0;
				row.setLeaseUntil((Date) args[4]);
				return 1;
			}
			case "casReleaseLease": {
				if (!owns((String) args[1], (Long) args[2])) return 0;
				row.setLeaseOwner(null);
				row.setLeaseUntil(null);
				row.setLeaseVersion(version() + 1);
				return 1;
			}
			case "casMarkConsumed": {
				if (!owns((String) args[1], (Long) args[2])) return 0;
				row.setStatus(ExecutionCheckpoint.STATUS_CONSUMED);
				row.setResumedExecutionId((String) args[3]);
				row.setLeaseOwner(null);
				row.setLeaseUntil(null);
				row.setLeaseVersion(version() + 1);
				return 1;
			}
			default:
				throw new UnsupportedOperationException(method.getName());
			}
		}

		boolean owns(String owner, long token) {
			return ExecutionCheckpoint.STATUS_READY.equals(row.getStatus())
					&& owner.equals(row.getLeaseOwner()) && version() == token;
		}
	}

	static void fencing() {
		FakeCheckpointDb db = new FakeCheckpointDb();
		CheckpointService service = new CheckpointService(db.repository());

		Long tokenA = service.acquireLease("cp1", "ownerA");
		assertTrue(tokenA != null && tokenA == 1L, "A acquires, token=1");
		assertTrue(service.acquireLease("cp1", "ownerB") == null, "B blocked while A lease valid");
		assertTrue(service.renewLease("cp1", "ownerA", tokenA), "A renews with token");
		assertTrue(!service.renewLease("cp1", "ownerA", tokenA + 99), "wrong token cannot renew");
		assertTrue(!service.releaseLease("cp1", "ownerB", tokenA), "non-owner cannot release");
		assertTrue(!service.markConsumed("cp1", "execX", null, null), "no token cannot write checkpoint");
		assertTrue(!service.markConsumed("cp1", "execX", "ownerA", null), "owner without token cannot write");

		// A 租约过期，B 抢占 -> token 单调递增，A 成为旧持有者
		db.row.setLeaseUntil(new Date(System.currentTimeMillis() - 1000));
		Long tokenB = service.acquireLease("cp1", "ownerB");
		assertTrue(tokenB != null && tokenB > tokenA, "B steals expired lease, token increases");
		assertTrue(!service.renewLease("cp1", "ownerA", tokenA), "stale holder cannot renew");
		assertTrue(!service.releaseLease("cp1", "ownerA", tokenA), "stale holder cannot release B lease");
		assertTrue("ownerB".equals(db.row.getLeaseOwner()), "B lease intact after stale release attempt");
		assertTrue(!service.markConsumed("cp1", "execA", "ownerA", tokenA),
				"stale holder cannot write checkpoint");
		assertTrue(ExecutionCheckpoint.STATUS_READY.equals(db.row.getStatus()),
				"checkpoint still READY after stale write attempt");

		// B 正常续期 + 写 checkpoint；写后 token 失效、不可再抢
		assertTrue(service.renewLease("cp1", "ownerB", tokenB), "B renews");
		assertTrue(service.markConsumed("cp1", "execB", "ownerB", tokenB), "B marks consumed");
		assertTrue(ExecutionCheckpoint.STATUS_CONSUMED.equals(db.row.getStatus()), "consumed");
		assertTrue(!service.markConsumed("cp1", "execB2", "ownerB", tokenB), "token invalid after consume");
		assertTrue(service.acquireLease("cp1", "ownerC") == null, "consumed checkpoint cannot be leased");

		// 释放后 token 失效；同持有者重抢也换新 token
		FakeCheckpointDb db2 = new FakeCheckpointDb();
		CheckpointService service2 = new CheckpointService(db2.repository());
		Long t1 = service2.acquireLease("cp1", "ownerA");
		Long t2 = service2.acquireLease("cp1", "ownerA");
		assertTrue(t2 != null && t2 > t1, "same owner re-acquire bumps token");
		assertTrue(!service2.renewLease("cp1", "ownerA", t1), "old token invalid after re-acquire");
		assertTrue(service2.releaseLease("cp1", "ownerA", t2), "release with current token");
		assertTrue(!service2.renewLease("cp1", "ownerA", t2), "token invalid after release");
		Long t3 = service2.acquireLease("cp1", "ownerB");
		assertTrue(t3 != null && t3 > t2, "acquire after release gets larger token");

		// CAS 落空（版本被并发改动）时重读重试成功
		FakeCheckpointDb db3 = new FakeCheckpointDb();
		db3.sabotageNextAcquire = true;
		CheckpointService service3 = new CheckpointService(db3.repository());
		Long tRetry = service3.acquireLease("cp1", "ownerA");
		assertTrue(tRetry != null && tRetry == 2L, "acquire retries after CAS version race");

		// 存量行 lease_version=null 按 0 处理
		FakeCheckpointDb db4 = new FakeCheckpointDb();
		db4.row.setLeaseVersion(null);
		CheckpointService service4 = new CheckpointService(db4.repository());
		assertTrue(Objects.equals(service4.acquireLease("cp1", "ownerA"), 1L),
				"legacy null version acquires with token=1");
	}

	/* ---------- restart_node 下游去重 ---------- */

	static GitleeNode node(String id, GitleeNode... next) {
		GitleeNode node = new GitleeNode();
		node.setNodeId(id);
		node.setNodeName(id);
		node.setNextNodes(new ArrayList<>(List.of(next)));
		return node;
	}

	@SuppressWarnings("unchecked")
	static void resumeDedupHelpers() throws Exception {
		// A->B->C, A->D->C（菱形）
		GitleeNode c = node("C");
		GitleeNode b = node("B", c);
		GitleeNode d = node("D", c);
		GitleeNode a = node("A", b, d);
		GitleeNode root = node("root", a);

		Method minimal = Gitlee.class.getDeclaredMethod("minimalResumeRoots", GitleeNode.class, List.class);
		minimal.setAccessible(true);
		assertEquals(List.of("A"), minimal.invoke(null, root, List.of("B", "A", "C")),
				"ancestor covers descendants in failed queue");
		assertEquals(List.of("B", "D"), minimal.invoke(null, root, List.of("B", "D")),
				"siblings both kept");
		assertEquals(List.of("B"), minimal.invoke(null, root, List.of("C", "B", "B")),
				"descendant + duplicate dropped");
		assertEquals(List.of("X"), minimal.invoke(null, root, List.of("X")),
				"unknown node kept for caller to skip");

		Method skip = Gitlee.class.getDeclaredMethod("resumeSkipNodes",
				GitleeNode.class, List.class, Map.class, Set.class);
		skip.setAccessible(true);
		// 已完成 A,B,C,D,E；根=A；B 循环只跑到 0/3 未跑完 -> 不跳过 B 及其后代 C
		// （C 是迭代内节点，每轮都要执行；跳过会丢剩余迭代输出），无关的 D,E 可跳过
		assertEquals(Set.of("D", "E"), skip.invoke(null, root, List.of("A", "B", "C", "D", "E"),
				Map.of("B", List.of(0, 3)), Set.of("A")),
				"skip completed except root, unfinished loop & its descendants");
		// B 循环跑完 2/3 -> B,C 可跳过
		assertEquals(Set.of("B", "C"), skip.invoke(null, root, List.of("A", "B", "C"),
				Map.of("B", List.of(2, 3)), Set.of("A")), "finished loop node skipped");
		assertEquals(Set.of(), skip.invoke(null, root, List.of(), Map.of(), Set.of("A")), "empty completed");
		// 续跑根本身是未跑完循环 B：后代 C 不跳过，无关 D 跳过
		assertEquals(Set.of("D"), skip.invoke(null, root, List.of("B", "C", "D"),
				Map.of("B", List.of(1, 3)), Set.of("B")),
				"unfinished loop root descendants not skipped");

		// 续跑根提升：失败节点在未跑完循环内 -> 提升到最外层未跑完循环祖先
		Method resumeRoot = Gitlee.class.getDeclaredMethod("resumeRootId",
				GitleeNode.class, String.class, Map.class);
		resumeRoot.setAccessible(true);
		// root->A->B->C，A/B 均未跑完，失败在 C -> 提升到 A（最外层）
		assertEquals("A", resumeRoot.invoke(null, root, "C",
				Map.of("A", List.of(1, 10), "B", List.of(0, 3))),
				"escalate to outermost unfinished loop ancestor");
		// 只有 B 未跑完 -> 提升到 B
		assertEquals("B", resumeRoot.invoke(null, root, "C", Map.of("B", List.of(0, 3))),
				"escalate to unfinished loop ancestor");
		// 失败节点本身是未跑完循环 -> 根不变
		assertEquals("B", resumeRoot.invoke(null, root, "B", Map.of("B", List.of(0, 3))),
				"unfinished loop itself stays root");
		// 无未跑完循环 -> 根不变
		assertEquals("C", resumeRoot.invoke(null, root, "C", Map.of("B", List.of(2, 3))),
				"no unfinished loop, root unchanged");

		Method parse = Gitlee.class.getDeclaredMethod("parseCompletedNodes", String.class);
		parse.setAccessible(true);
		assertEquals(List.of("A", "B"), parse.invoke(null, "[\"A\",\"B\"]"), "parse completed json");
		assertEquals(List.of(), parse.invoke(null, "not-json"), "bad completed json -> empty");
	}

	/* ---------- itemKey URL 规范化 ---------- */

	static void urlNormalization() {
		// 同一资源的等价写法
		String[][] equal = {
			{ "HTTP://Example.COM:80/a/b/", "http://example.com/a/b" },
			{ "https://example.com:443/a", "https://example.com/a#section" },
			{ "https://example.com./a", "https://example.com/a" },
			{ "https://example.com", "https://example.com/" },
			{ "https://example.com/a?b=2&a=1", "https://example.com/a?a=1&b=2" },
			{ "https://example.com/a?a=2&a=1", "https://example.com/a?a=1&a=2" },
			{ "https://example.com/%7Euser/%41", "https://example.com/~user/A" },
			{ "https://example.com/a%2fb", "https://example.com/a%2Fb" },
			{ "https://example.com/x/../a/./b", "https://example.com/a/b" },
			{ "https://example.com/%e4%b8%ad", "https://example.com/中" },
			{ "https://example.com:0443/a", "https://example.com/a" },
			{ "  https://example.com/a  ", "https://example.com/a" },
			{ "https://example.com/a?", "https://example.com/a" },
			{ "//EXAMPLE.com/a/", "//example.com/a" },
		};
		for (String[] pair : equal) {
			assertEquals(DedupService.normalizeItemKey(pair[0]), DedupService.normalizeItemKey(pair[1]),
					"equivalent urls: " + pair[0] + " ~ " + pair[1]);
			assertEquals(DedupService.hash("s", pair[0]), DedupService.hash("s", pair[1]),
					"equivalent url hash: " + pair[0]);
		}
		// 不同资源不得误合并
		String[][] distinct = {
			{ "https://example.com/A", "https://example.com/a" },       // 路径大小写敏感
			{ "https://example.com:8443/a", "https://example.com/a" },  // 非默认端口
			{ "http://example.com/a", "https://example.com/a" },        // scheme 不同
			{ "https://example.com/a%2Fb", "https://example.com/a/b" }, // %2F != /
			{ "https://example.com/a?x=1", "https://example.com/a?x=2" },
			{ "https://example.com/a?utm_source=x", "https://example.com/a" }, // 不擅自删参数
			{ "https://a.example.com/x", "https://b.example.com/x" },
		};
		for (String[] pair : distinct) {
			assertTrue(!DedupService.normalizeItemKey(pair[0])
					.equals(DedupService.normalizeItemKey(pair[1])),
					"distinct urls: " + pair[0] + " !~ " + pair[1]);
		}
		// 非 URL key 只去首尾空白
		assertEquals("item-123", DedupService.normalizeItemKey("  item-123 "), "non-url trim");
		assertEquals("AbC", DedupService.normalizeItemKey("AbC"), "non-url case preserved");
		assertEquals("", DedupService.normalizeItemKey(null), "null key");
		assertEquals("mailto:A@Example.com", DedupService.normalizeItemKey("mailto:A@Example.com"),
				"opaque uri untouched");
		assertEquals("https://example.com/a/b",
				DedupService.normalizeItemKey("HTTPS://Example.COM:443/a/b/#frag"), "exact normalized form");
	}

	/* ---------- DedupService 旧 hash 兼容 + 并发插入 ---------- */

	static class FakeJdbc extends JdbcTemplate {
		final Map<String, String> rows = new HashMap<>(); // key_hash -> key_value
		final Map<String, Integer> hits = new HashMap<>();
		boolean hideNextSelect; // 模拟 seen 后、insert 前被并发插入

		@Override
		@SuppressWarnings("unchecked")
		public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
			if (hideNextSelect) {
				hideNextSelect = false;
				return (T) Integer.valueOf(0);
			}
			long count = 0;
			for (Object arg : args) {
				if (rows.containsKey(String.valueOf(arg))) count++;
			}
			if (requiredType == Long.class) return (T) Long.valueOf(count);
			return (T) Integer.valueOf((int) count);
		}

		@Override
		public int update(String sql, Object... args) {
			if (sql.startsWith("insert")) {
				String hash = String.valueOf(args[2]);
				if (rows.containsKey(hash)) throw new DuplicateKeyException("uk_dedup_key_hash");
				rows.put(hash, String.valueOf(args[3]));
				hits.put(hash, 1);
				return 1;
			}
			if (sql.startsWith("update")) {
				int updated = 0;
				for (Object arg : args) {
					String hash = String.valueOf(arg);
					if (rows.containsKey(hash)) {
						hits.merge(hash, 1, Integer::sum);
						updated++;
					}
				}
				return updated;
			}
			throw new UnsupportedOperationException(sql);
		}
	}

	static void dedupServiceLegacyAndRace() {
		FakeJdbc jdbc = new FakeJdbc();
		DedupService dedup = new DedupService(jdbc);
		assertTrue(dedup.markIfNew("s", "HTTPS://Example.COM:443/a/?b=2&a=1#x", null), "first mark new");
		assertTrue(!dedup.markIfNew("s", "https://example.com/a?a=1&b=2", null),
				"url variant recognized as seen");
		assertTrue(dedup.seen("s", "https://EXAMPLE.com/a/?a=1&b=2"), "seen by variant");
		assertEquals("https://example.com/a?a=1&b=2",
				jdbc.rows.get(DedupService.hash("s", "https://example.com/a?a=1&b=2")),
				"stored key_value normalized");

		// 存量旧记录（原始 key hash）：相同原始 key 仍被认出，不重复采集；
		// 但旧记录的 URL 变体认不出（旧 hash 无从反推），会按新规范化 key 再采一次后收敛
		String raw = "https://Example.com/legacy/";
		jdbc.rows.put(DedupService.legacyHash("s", raw), raw);
		assertTrue(dedup.seen("s", raw), "legacy record seen via old hash");
		assertTrue(!dedup.markIfNew("s", raw, null), "legacy record not re-collected");
		assertTrue(dedup.markIfNew("s", "https://example.com/legacy", null),
				"legacy variant re-collected once under normalized key");
		assertTrue(!dedup.markIfNew("s", "https://EXAMPLE.com/legacy/", null),
				"after that variants converge");

		// 并发同 key：seen 未命中但 insert 撞唯一索引 -> 视为已采不抛错
		String raced = "https://example.com/raced";
		jdbc.rows.put(DedupService.hash("s", raced), raced);
		jdbc.hits.put(DedupService.hash("s", raced), 1);
		jdbc.hideNextSelect = true;
		assertTrue(!dedup.markIfNew("s", raced, null), "concurrent insert treated as seen");
		assertEquals(2, jdbc.hits.get(DedupService.hash("s", raced)), "hit count bumped on race");

		// 延迟 flush：context 内暂存本地判重（等价写法只首次放行），flush 前库内无标记，
		// flush 后落库且 occurrences 逐次计 hit
		org.gitlee.flow.context.GitleeContext ctx = new org.gitlee.flow.context.GitleeContext();
		String key = "https://example.com/pending";
		assertTrue(ctx.addPendingDedupMark("s", key, DedupService.hash("s", key)),
				"pending first occurrence local-new");
		assertTrue(!ctx.addPendingDedupMark("s", "HTTPS://EXAMPLE.com/pending/",
				DedupService.hash("s", "HTTPS://EXAMPLE.com/pending/")),
				"pending equivalent variant local-duplicate");
		assertTrue(!dedup.seen("s", key), "pending mark not in db before flush");
		assertEquals(1, dedup.flushPendingMarks(ctx.drainPendingDedupMarks(), null),
				"flush one distinct pending mark");
		assertTrue(dedup.seen("s", key), "pending mark in db after flush");
		assertEquals(2, jdbc.hits.get(DedupService.hash("s", key)),
				"flush occurrences counted as hits (insert + 1 bump)");
		assertTrue(ctx.getPendingDedupMarks().isEmpty(), "pending drained after flush");
	}

	static void assertTrue(boolean condition, String label) {
		if (!condition) throw new AssertionError(label);
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
		}
	}
}

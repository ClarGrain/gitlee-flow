package org.gitlee.flow.context;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gitlee.flow.model.GitleeLog;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.GitleeOutput;
import org.gitlee.flow.utils.ThreadPool;

/**
 * 爬虫上下文集合
 * @author jmxd
 *
 */
public class GitleeContext extends HashMap<String, Object>{
	
	private static final Logger log = LoggerFactory.getLogger(GitleeContext.class);
	
	private String id = UUID.randomUUID().toString().replace("-", "");
	
	private static final long serialVersionUID = 8379177178417619790L;
	/**
	 * 爬虫输出参数列表
	 */
	/** 输出列表线程安全：循环节点多线程并发 addOutput 不得丢行/损坏 ArrayList */
	private volatile List<GitleeOutput> outputs = new CopyOnWriteArrayList<>();
	
	private ThreadPool threadPool;
	
	private GitleeNode rootNode;
	
	/** 跨线程可见：取消线程写、执行线程读，必须 volatile */
	private volatile boolean running = true;
	private volatile String stopReason;
	private final java.util.concurrent.atomic.AtomicBoolean stopRequested = new java.util.concurrent.atomic.AtomicBoolean();
	/** 取消钩子：HTTP 断开 / SQL Statement.cancel / 浏览器 close / Future.cancel 等真停动作 */
	private final Set<Runnable> cancellationHooks = ConcurrentHashMap.newKeySet();
	/** 调试去重本地已见集合（只在本 context 内，不写正式去重库） */
	private final Set<String> debugDedupSeen = ConcurrentHashMap.newKeySet();

	/**
	 * 待落库去重标记（identity=scope+规范化 key 的 hash）：去重节点执行时只暂存
	 * 并在本 context 内本地判重，不立即写去重库；执行收尾输出成功落库后才统一
	 * flush（见 Gitlee.finishRecord）。进程被 kill -9 时标记与输出一同丢失，
	 * 重启重跑不会被去重误跳过而丢数据。occurrences 记录同 key 在本执行内
	 * 出现次数，flush 时逐次 markIfNew 以保持 hit_count 语义。
	 */
	public static final class PendingDedupMark {
		private final String scope;
		private final String key;
		private final java.util.concurrent.atomic.AtomicInteger occurrences =
				new java.util.concurrent.atomic.AtomicInteger(1);

		private PendingDedupMark(String scope, String key) {
			this.scope = scope;
			this.key = key;
		}

		public String getScope() { return scope; }
		public String getKey() { return key; }
		public int getOccurrences() { return occurrences.get(); }
	}

	private final Map<String, PendingDedupMark> pendingDedupMarks = new ConcurrentHashMap<>();

	/**
	 * 暂存一条待落库去重标记并做批内本地判重：返回 true=本执行内首次出现。
	 * identity 须为 scope+规范化 key 的稳定标识（DedupService.hash），
	 * 使同一资源的等价写法在本执行内也只放行一次。
	 */
	public boolean addPendingDedupMark(String scope, String key, String identity) {
		PendingDedupMark fresh = new PendingDedupMark(scope, key);
		PendingDedupMark existing = pendingDedupMarks.putIfAbsent(
				String.valueOf(identity), fresh);
		if (existing == null) {
			return true;
		}
		existing.occurrences.incrementAndGet();
		return false;
	}

	public List<PendingDedupMark> getPendingDedupMarks() {
		return new ArrayList<>(pendingDedupMarks.values());
	}

	/** 取出并清空待落库去重标记（输出落库成功后 flush 时调用，只应调用一次） */
	public List<PendingDedupMark> drainPendingDedupMarks() {
		List<PendingDedupMark> marks = new ArrayList<>(pendingDedupMarks.values());
		pendingDedupMarks.clear();
		return marks;
	}

	/**
	 * 失败率优雅停批标记：与硬停（running=false，取消/超时真停）区分。
	 * 停批后不再派发新的循环迭代，但已提交/在途任务及其下游继续跑完（排空），
	 * 使 checkpoint 循环游标之前的迭代都真正完成、输出与去重标记对齐，
	 * from_failure 续爬不丢排队中的迭代。
	 */
	private volatile boolean batchStopped;

	public boolean isBatchStopped() { return batchStopped; }

	/** 请求优雅停批（失败率超阈值）：不 interrupt、不丢弃排队任务，只停新迭代。幂等。 */
	public void requestBatchStop(String reason) {
		if (!running) {
			return; // 已硬停，硬停语义优先
		}
		if (stopReason == null) {
			stopReason = reason == null ? "failure-rate" : reason;
		}
		this.paused = false;
		this.batchStopped = true;
	}

	/** 续跑执行收尾不另存 checkpoint：失败时保留原 checkpoint 供再次续跑，避免双 READY */
	private volatile boolean suppressCheckpointSave;

	public boolean isSuppressCheckpointSave() { return suppressCheckpointSave; }
	public void setSuppressCheckpointSave(boolean suppress) { this.suppressCheckpointSave = suppress; }

	/** 本次执行中节点级错误（线程安全），用于执行历史判定成败与记录错误信息 */
	private final List<String> errors = Collections.synchronizedList(new ArrayList<>());

	public void addError(String error){
		if(error != null && !error.isBlank()){
			this.errors.add(error);
		}
	}

	public List<String> getErrors(){
		synchronized(this.errors){
			return new ArrayList<>(this.errors);
		}
	}

	public boolean hasErrors(){
		return !this.errors.isEmpty();
	}

	/* ---- checkpoint 追踪：已完成节点 / 循环进度 / 首个失败点 / 最近变量 ---- */
	private final List<String> completedNodeIds = new CopyOnWriteArrayList<>();
	private final Map<String, int[]> loopProgress = new ConcurrentHashMap<>();
	private volatile String failedNodeId;
	private volatile String failedNodeName;
	private volatile Map<String, Object> failedVariables;
	private volatile Throwable failedError;
	private volatile String lastNodeId;
	private volatile String lastNodeName;
	private volatile Map<String, Object> lastVariables;
	/** 单节点调试隔离标记：去重等写正式数据的节点在此模式下只模拟不落库 */
	private volatile boolean debugMode;
	/** 续跑时指定节点循环起始下标（nodeId -> 起始迭代），消费后移除 */
	private final Map<String, Integer> resumeLoopStart = new ConcurrentHashMap<>();
	/**
	 * 续跑时跳过的已完成节点（checkpoint completedNodes 减续跑根节点与未跑完的循环节点）：
	 * 命中的节点不重复执行（防重复输出/副作用），只透传变量到其下游。
	 * 普通执行为空集，不影响正常流程（含菱形汇合的多次执行）。
	 */
	private final java.util.Set<String> resumeSkipNodeIds = ConcurrentHashMap.newKeySet();

	public boolean isDebugMode() { return debugMode; }
	public void setDebugMode(boolean debugMode) { this.debugMode = debugMode; }
	public List<String> getCompletedNodeIds() { return new ArrayList<>(completedNodeIds); }
	public Map<String, int[]> getLoopProgress() { return loopProgress; }
	public String getFailedNodeId() { return failedNodeId; }
	public String getFailedNodeName() { return failedNodeName; }
	public Map<String, Object> getFailedVariables() { return failedVariables; }
	public Throwable getFailedError() { return failedError; }
	public String getLastNodeId() { return lastNodeId; }
	public String getLastNodeName() { return lastNodeName; }
	public Map<String, Object> getLastVariables() { return lastVariables; }
	public Map<String, Integer> getResumeLoopStart() { return resumeLoopStart; }
	public java.util.Set<String> getResumeSkipNodeIds() { return resumeSkipNodeIds; }

	public void recordNodeStart(GitleeNode node, Map<String, Object> variables, int loopIndex, int loopCount) {
		if (node == null) return;
		this.lastNodeId = node.getNodeId();
		this.lastNodeName = node.getNodeName();
		this.lastVariables = variables == null ? null : deepCopyVariables(variables);
		if (node.getNodeId() != null && loopCount > 1) {
			loopProgress.put(node.getNodeId(), new int[] { loopIndex, loopCount });
		}
	}

	private final java.util.concurrent.atomic.AtomicInteger successCount = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.concurrent.atomic.AtomicInteger failureCount = new java.util.concurrent.atomic.AtomicInteger();
	private final List<Map<String, Object>> failedQueue = new CopyOnWriteArrayList<>();
	private volatile boolean paused;

	public boolean isPaused() { return paused; }
	public void setPaused(boolean paused) { this.paused = paused; }
	public int getSuccessCount() { return successCount.get(); }
	public int getFailureCount() { return failureCount.get(); }
	public List<Map<String, Object>> getFailedQueue() { return new ArrayList<>(failedQueue); }

	/** 暂停等待：pause 后节点执行前阻塞轮询，cancel(running=false) 立即放行退出 */
	public void awaitIfPaused() {
		while (paused && running) {
			try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
		}
	}

	public void recordNodeSuccess(GitleeNode node) {
		successCount.incrementAndGet();
		if (node != null && node.getNodeId() != null && !completedNodeIds.contains(node.getNodeId())) {
			completedNodeIds.add(node.getNodeId());
		}
	}

	private final List<Map<String, Object>> nodeTimings = new CopyOnWriteArrayList<>();
	public List<Map<String, Object>> getNodeTimings() { return new ArrayList<>(nodeTimings); }
	public void addNodeTiming(GitleeNode node, long durationMs, boolean success) {
		if (node == null || nodeTimings.size() >= 500) return;
		Map<String, Object> item = new HashMap<>();
		item.put("nodeId", node.getNodeId());
		item.put("nodeName", node.getNodeName());
		item.put("durationMs", durationMs);
		item.put("status", success ? "SUCCESS" : "FAILED");
		nodeTimings.add(item);
	}

	public void recordNodeFailureEntry(GitleeNode node, int loopIndex, Throwable error) {
		failureCount.incrementAndGet();
		if (failedQueue.size() < 1000 && node != null) {
			Map<String, Object> entry = new HashMap<>();
			entry.put("nodeId", node.getNodeId());
			entry.put("nodeName", node.getNodeName());
			entry.put("loopIndex", loopIndex);
			entry.put("error", error == null ? null : String.valueOf(error.getMessage()));
			failedQueue.add(entry);
		}
	}

	/** 只记首个失败点（并发多失败时 checkpoint 以首个为准） */
	public synchronized void recordNodeFailure(GitleeNode node, Map<String, Object> variables, Throwable error) {
		if (this.failedNodeId != null || node == null) return;
		this.failedNodeId = node.getNodeId();
		this.failedNodeName = node.getNodeName();
		this.failedVariables = variables == null ? null : deepCopyVariables(variables);
		this.failedError = error;
	}
	
	/** 返回快照副本，调用方迭代/修改不影响执行中共享列表 */
	public List<GitleeOutput> getOutputs() {
		return new ArrayList<>(outputs);
	}

	/** 试跑/限量运行上限（0=不限）：循环次数与输出条数均截断到此值 */
	private int runLimit = 0;
	public int getRunLimit(){ return runLimit; }
	public void setRunLimit(int runLimit){ this.runLimit = Math.max(0, runLimit); }
	public boolean isOutputLimitReached(){
		return runLimit > 0 && outputs.size() >= runLimit;
	}

	/** 单次运行请求总量上限（0=不限，合规默认由引擎设 5000）与已发请求计数 */
	private int maxRequests = 0;
	private final java.util.concurrent.atomic.AtomicInteger requestCount = new java.util.concurrent.atomic.AtomicInteger();
	public int getMaxRequests(){ return maxRequests; }
	public void setMaxRequests(int maxRequests){ this.maxRequests = Math.max(0, maxRequests); }
	public int getRequestCount(){ return requestCount.get(); }
	/** 计数并检查上限，超限抛错停流程 */
	public int incrementRequestCount(){
		int n = requestCount.incrementAndGet();
		if(maxRequests > 0 && n > maxRequests){
			throw new IllegalStateException("已达单次运行请求总量上限 " + maxRequests + "，停止抓取（可调 root max-requests 或参数 __maxRequests）");
		}
		return n;
	}
	
	
	public boolean isRunning() {
		return running;
	}

	public String getStopReason() {
		return stopReason;
	}

	/**
	 * setRunning(false) 不是只打标记：立即执行全部取消钩子（断 HTTP/SQL/浏览器）
	 * 并 shutdownNow 线程池（interrupt 执行线程、丢弃排队任务）。
	 * setRunning(true) 为上下文复用重置（清钩子/停止原因/调试去重本地集）。
	 */
	public void setRunning(boolean running) {
		if (running) {
			this.stopRequested.set(false);
			this.stopReason = null;
			this.cancellationHooks.clear();
			this.debugDedupSeen.clear();
			this.pendingDedupMarks.clear();
			this.batchStopped = false;
			this.suppressCheckpointSave = false;
			this.paused = false;
			this.running = true;
		} else {
			requestStop("cancelled");
		}
	}

	/** 请求停止并真停：幂等。reason: cancelled/timeout/failure-rate 等。 */
	public void requestStop(String reason) {
		this.stopReason = reason == null ? "cancelled" : reason;
		this.running = false;
		this.paused = false;
		if (!this.stopRequested.compareAndSet(false, true)) {
			return;
		}
		List<Runnable> hooks = new ArrayList<>(cancellationHooks);
		cancellationHooks.clear();
		for (Runnable hook : hooks) {
			try {
				hook.run();
			} catch (Throwable ignored) {
				// 单个钩子失败不阻断其余真停动作
			}
		}
		ThreadPool pool = this.threadPool;
		if (pool != null) {
			try {
				pool.shutdownNow();
			} catch (Throwable ignored) {
			}
		}
	}

	/**
	 * 注册取消钩子，返回注销句柄（try-with-resources）。
	 * 若已停止则立即执行钩子，避免注册竞态下连接/进程漏停。
	 */
	/** 取消钩子注销句柄（close 不抛异常，可直接 try-with-resources） */
	public interface CancellationHook extends AutoCloseable {
		@Override
		void close();
	}

	public CancellationHook registerCancellationHook(Runnable hook) {
		if (hook == null) {
			return () -> { };
		}
		if (stopRequested.get() || !running) {
			try {
				hook.run();
			} catch (Throwable ignored) {
			}
			return () -> { };
		}
		cancellationHooks.add(hook);
		// 注册期间被停止：requestStop 可能已取走快照，这里补跑
		if (stopRequested.get() && cancellationHooks.remove(hook)) {
			try {
				hook.run();
			} catch (Throwable ignored) {
			}
		}
		return () -> cancellationHooks.remove(hook);
	}

	/** 协作取消检查点：长循环/分块读/重试前调用 */
	public void checkRunning() {
		if (!running) {
			throw new CancellationException("执行已停止（" + stopReason + "）");
		}
	}

	/** 调试去重：仅本 context 本地判重，返回 true=本地首次出现 */
	public boolean markDebugDedupIfNew(String scope, String key) {
		return debugDedupSeen.add(String.valueOf(scope) + "\u0000" + String.valueOf(key));
	}

	/**
	 * 变量深拷贝（Map/集合/数组/Date 递归，防环）：调试输入、checkpoint 快照与
	 * 后续节点对嵌套集合的原地修改互相隔离。resp 等复杂对象保持引用（只读使用）。
	 */
	public static Map<String, Object> deepCopyVariables(Map<String, Object> variables) {
		if (variables == null) {
			return null;
		}
		Map<String, Object> copy = new LinkedHashMap<>();
		IdentityHashMap<Object, Object> seen = new IdentityHashMap<>();
		for (Map.Entry<String, Object> entry : variables.entrySet()) {
			copy.put(entry.getKey(), deepCopyValue(entry.getValue(), seen));
		}
		return copy;
	}

	public static Object deepCopyValue(Object value) {
		return deepCopyValue(value, new IdentityHashMap<>());
	}

	private static Object deepCopyValue(Object value, IdentityHashMap<Object, Object> seen) {
		if (value == null || value instanceof CharSequence || value instanceof Number
				|| value instanceof Boolean || value instanceof Character || value instanceof Enum) {
			return value;
		}
		if (value instanceof Date date) {
			return date.clone();
		}
		Object existing = seen.get(value);
		if (existing != null) {
			return existing;
		}
		if (value instanceof Map<?, ?> map) {
			Map<Object, Object> copy = new LinkedHashMap<>();
			seen.put(value, copy);
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				copy.put(entry.getKey(), deepCopyValue(entry.getValue(), seen));
			}
			return copy;
		}
		if (value instanceof Set<?> set) {
			Set<Object> copy = new LinkedHashSet<>();
			seen.put(value, copy);
			for (Object item : set) {
				copy.add(deepCopyValue(item, seen));
			}
			return copy;
		}
		if (value instanceof Collection<?> collection) {
			List<Object> copy = new ArrayList<>(collection.size());
			seen.put(value, copy);
			for (Object item : collection) {
				copy.add(deepCopyValue(item, seen));
			}
			return copy;
		}
		if (value.getClass().isArray()) {
			int length = Array.getLength(value);
			Object copy = Array.newInstance(value.getClass().getComponentType(), length);
			seen.put(value, copy);
			for (int i = 0; i < length; i++) {
				Array.set(copy, i, deepCopyValue(Array.get(value, i), seen));
			}
			return copy;
		}
		return value;
	}

	public void setOutputs(List<GitleeOutput> outputs) {
		this.outputs = outputs == null ? new CopyOnWriteArrayList<>()
				: new CopyOnWriteArrayList<>(outputs);
	}
	
	public void addOutput(GitleeOutput output){
		if(isOutputLimitReached()){
			return;
		}
		this.outputs.add(output);
	}
	
	
	public ThreadPool getThreadPool() {
		return threadPool;
	}

	public void setThreadPool(ThreadPool threadPool) {
		this.threadPool = threadPool;
	}
	
	public GitleeNode getRootNode() {
		return rootNode;
	}

	public void setRootNode(GitleeNode rootNode) {
		this.rootNode = rootNode;
	}
	
	public String getId() {
		return id;
	}
	
	public void info(String message,Object ... variables){
		log("info",message,variables);
	}
	
	public void debug(String message,Object ... variables){
		log("debug",message,variables);
	}
	
	public void error(String message,Object ... variables){
		log("error",message,variables);
	}

	public void log(String level,String message,Object ... variables){
		if("info".equals(level)){
			log.info(message,variables);
		}else if("debug".equals(level) && log.isDebugEnabled()){
			log.debug(message,variables);
		}else if("error".equals(level)){
			log.error(message, variables);
		}
		this.log(new GitleeLog(level, message, variables));
	}
	
	public void log(GitleeLog log){
		
	}

	/**
	 * 节点实时进度事件（可重写，默认空实现）。
	 * type: nodeStart（executor 执行前）/ nodeEnd（执行成功后）/ nodeError（执行异常）；
	 * variables 为该节点当前变量（实现方如需外发应先做快照截断，见 VariableSnapshot）。
	 * 事件回调异常不应影响流程执行，调用方已兜底。
	 */
	public void nodeEvent(String type, GitleeNode node, Map<String, Object> variables){
	}
}

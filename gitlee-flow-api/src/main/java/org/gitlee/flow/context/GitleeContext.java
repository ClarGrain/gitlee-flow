package org.gitlee.flow.context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
	private List<GitleeOutput> outputs = new ArrayList<>();
	
	private ThreadPool threadPool;
	
	private GitleeNode rootNode;
	
	private boolean running = true;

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

	public void recordNodeStart(GitleeNode node, Map<String, Object> variables, int loopIndex, int loopCount) {
		if (node == null) return;
		this.lastNodeId = node.getNodeId();
		this.lastNodeName = node.getNodeName();
		this.lastVariables = variables == null ? null : new HashMap<>(variables);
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
		this.failedVariables = variables == null ? null : new HashMap<>(variables);
		this.failedError = error;
	}
	
	public List<GitleeOutput> getOutputs() {
		return outputs;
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

	public void setRunning(boolean running) {
		this.running = running;
	}

	public void setOutputs(List<GitleeOutput> outputs) {
		this.outputs = outputs;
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

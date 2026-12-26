package org.gitlee.flow.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.annotation.PostConstruct;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.ExpressionHolder;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.plugin.PluginLoader;
import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.gitlee.flow.core.service.AlertService;
import org.gitlee.flow.core.service.CheckpointService;
import org.gitlee.flow.core.service.ExecutionOutputService;
import org.gitlee.flow.core.service.ExecutionRecordService;
import org.gitlee.flow.core.service.FailureClassifier;
import org.gitlee.flow.core.service.VariableCodec;
import org.gitlee.flow.core.utils.GitleeFlowUtils;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.listener.GitleeListener;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.GitleeOutput;
import org.gitlee.flow.utils.Maps;
import org.gitlee.flow.utils.ThreadPool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 爬虫的核心类
 * 
 * @author jmxd
 *
 */
@Component
public class Gitlee {

	/**
	 * 节点执行器列表 当前爬虫的全部流程
	 */
	@Autowired
	private List<ShapeExecutor> executors;
	/**
	 * 选择器
	 */
	@Autowired
	private ExpressionEngine engine;

	@Autowired(required = false)
	private List<GitleeListener> listeners;

	@Autowired(required = false)
	private ExecutionRecordService executionRecordService;

	@Autowired(required = false)
	private AlertService alertService;

	@Autowired(required = false)
	private CheckpointService checkpointService;

	@Autowired(required = false)
	private ExecutionOutputService executionOutputService;

	@Autowired(required = false)
	private org.gitlee.flow.core.service.WebhookEventService webhookEventService;

	/** 调试并发上限（单节点调试隔离执行，超限拒绝） */
	@Value("${gitlee.debug.max-concurrent:4}")
	private int debugMaxConcurrent;

	/** 失败率停批默认阈值（0~1，流程根属性 failure-rate-threshold 可覆盖，<=0 关闭） */
	@Value("${gitlee.execution.failure-rate-threshold:0.5}")
	private double failureRateThreshold;

	@Value("${gitlee.execution.failure-rate-min-samples:20}")
	private int failureRateMinSamples;

	private final java.util.concurrent.Semaphore debugSemaphore = new java.util.concurrent.Semaphore(4);
	private final Map<String, GitleeContext> debugContexts = new java.util.concurrent.ConcurrentHashMap<>();
	private final Map<String, Thread> debugThreads = new java.util.concurrent.ConcurrentHashMap<>();
	/** 运行中执行注册表（pause/cancel 控制）：executionId -> context */
	private final Map<String, GitleeContext> runningContexts = new java.util.concurrent.ConcurrentHashMap<>();

	public boolean pauseExecution(String executionId) {
		GitleeContext context = runningContexts.get(executionId);
		if (context == null) return false;
		context.setPaused(true);
		return true;
	}

	public boolean unpauseExecution(String executionId) {
		GitleeContext context = runningContexts.get(executionId);
		if (context == null) return false;
		context.setPaused(false);
		return true;
	}

	public boolean cancelExecution(String executionId) {
		GitleeContext context = runningContexts.get(executionId);
		if (context == null) return false;
		context.setPaused(false);
		context.setRunning(false);
		return true;
	}

	public boolean cancelDebug(String debugId) {
		GitleeContext context = debugContexts.get(debugId);
		if (context == null) return false;
		context.setRunning(false);
		Thread thread = debugThreads.get(debugId);
		if (thread != null) thread.interrupt();
		return true;
	}

	/** 单流程线程数上限：流程 threadCount 超过时钳制到此值（默认 32） */
	@Value("${gitlee.execution.max-threads:32}")
	private int maxThreads;

	/** 待执行任务队列容量：<=0 自动取线程数*8；有界队列满时 submit 阻塞（背压） */
	@Value("${gitlee.execution.queue-capacity:0}")
	private int queueCapacity;

	private static Map<String, ShapeExecutor> executorMap = new HashMap<String, ShapeExecutor>();

	@PostConstruct
	private void init() {
		int permits = Math.max(1, debugMaxConcurrent);
		debugSemaphore.drainPermits();
		debugSemaphore.release(permits);
		// Spring bean 优先，ServiceLoader(SPI) 插件只补充未被占用的 shape；加载失败只告警
		executorMap = PluginLoader.mergeByKey(executors,
				PluginLoader.load(ShapeExecutor.class), ShapeExecutor::supportShape);
	}

	/** 已注册的节点 shape（含 SPI 插件，排序后），供 /gitlee/plugins 展示 */
	public List<String> shapeNames() {
		List<String> shapes = new ArrayList<>(executorMap.keySet());
		Collections.sort(shapes);
		return shapes;
	}

	/** 线程数钳制到 [1, maxThreads]（maxThreads 配置异常时按 32） */
	int clampThreads(int nThreads) {
		int max = maxThreads > 0 ? maxThreads : 32;
		return Math.min(max, Math.max(1, nThreads));
	}

	public List<GitleeOutput> run(GitleeFlow gitleeFlow, Map<String, Object> variables) {
		return run(gitleeFlow, variables, ExecutionRecord.TRIGGER_MANUAL);
	}

	/**
	 * 执行流程并落执行历史（sp_execution_record）。
	 * 成败判定：执行抛异常，或任一节点执行出错（context.errors 非空）即 FAILED。
	 * 落库失败不影响执行结果（ExecutionRecordService 内部已兜底）。
	 */
	public List<GitleeOutput> run(GitleeFlow gitleeFlow, Map<String, Object> variables, String triggerType) {
		if (variables == null) {
			variables = new HashMap<>();
		}
		String recordId = executionRecordService == null ? null
				: executionRecordService.start(gitleeFlow.getId(), gitleeFlow.getName(), triggerType);
		GitleeContext context = new GitleeContext();
		// 参数化试跑限量：variables.__limit>0 时循环与输出截断
		context.setRunLimit(NumberUtils.toInt(Objects.toString(variables.get("__limit"), "0"), 0));
		context.setMaxRequests(NumberUtils.toInt(Objects.toString(variables.get("__maxRequests"), "5000"), 5000));
		if (recordId != null) runningContexts.put(recordId, context);
		try {
			GitleeNode root = GitleeFlowUtils.loadXMLFromString(gitleeFlow.getXml());
			executeRoot(root, context, variables);
		} catch (Exception e) {
			finishRecord(recordId, context, e, gitleeFlow.getId(), gitleeFlow.getName(), gitleeFlow.getXml());
			throw e;
		} finally {
			if (recordId != null) runningContexts.remove(recordId);
		}
		finishRecord(recordId, context, null, gitleeFlow.getId(), gitleeFlow.getName(), gitleeFlow.getXml());
		return context.getOutputs();
	}

	public List<GitleeOutput> run(GitleeFlow gitleeFlow) {
		return run(gitleeFlow, new HashMap<>());
	}

	public List<GitleeOutput> runWithTest(GitleeNode root, GitleeContext context) {
		String flowName = root == null ? null : root.getStringJsonValue("flowName");
		String recordId = executionRecordService == null ? null
				: executionRecordService.start(null, flowName, ExecutionRecord.TRIGGER_TEST);
		try {
			// 开始不允许设置任何东西
			executeRoot(root, context, new HashMap<>());
		} catch (Exception e) {
			finishRecord(recordId, context, e, null, flowName, null);
			throw e;
		}
		finishRecord(recordId, context, null, null, flowName, null);
		context.info("测试完毕！");
		return context.getOutputs();
	}

	/** 展开 wrapAndThrow 等包装异常，错误信息里保留根因，便于失败记录排查 */
	static String describe(Throwable e) {
		Throwable root = e;
		while (root.getCause() != null && root.getCause() != root
				&& (root instanceof java.lang.reflect.UndeclaredThrowableException
						|| root instanceof java.lang.reflect.InvocationTargetException)) {
			root = root.getCause();
		}
		if (root != e && root.getCause() != null) {
			return root + "（根因: " + org.apache.commons.lang3.exception.ExceptionUtils.getRootCause(root) + "）";
		}
		return String.valueOf(root);
	}

	private void finishRecord(String recordId, GitleeContext context, Exception thrown,
			String flowId, String flowName, String flowXml) {
		if (executionRecordService == null || recordId == null) {
			evaluateAlerts(flowId, flowName);
			return;
		}
		List<String> errors = context.getErrors();
		boolean stopped = !context.isRunning();
		boolean success = thrown == null && errors.isEmpty() && !stopped;
		String errorMessage = null;
		if (!success) {
			StringBuilder sb = new StringBuilder();
			if (thrown != null) {
				sb.append(describe(thrown));
			}
			for (String error : errors) {
				if (sb.length() > 0) {
					sb.append("\n");
				}
				sb.append(error);
			}
			if (stopped && sb.length() == 0) {
				sb.append("执行被停止/取消");
			}
			errorMessage = sb.toString();
		}
		// 失败归因 + 页面快照（失败点变量优先，其次最近变量）
		String category = null;
		String snapshotHtml = null;
		if (!success) {
			Map<String, Object> vars = context.getFailedVariables() != null
					? context.getFailedVariables() : context.getLastVariables();
			Object[] snapshot = VariableCodec.respSnapshot(vars);
			snapshotHtml = (String) snapshot[1];
			Throwable cause = context.getFailedError() != null ? context.getFailedError() : thrown;
			category = FailureClassifier.classify(cause, (Integer) snapshot[0], snapshotHtml);
		}
		// 状态机：全成功 SUCCESS；有输出但有错误 PARTIALLY_SUCCEEDED；否则 FAILED
		String status = success ? ExecutionRecord.STATUS_SUCCESS
				: (!context.getOutputs().isEmpty() && thrown == null
						? ExecutionRecord.STATUS_PARTIALLY_SUCCEEDED : ExecutionRecord.STATUS_FAILED);
		executionRecordService.finish(recordId, status, context.getOutputs().size(), errorMessage,
				context.getOutputs(), category, snapshotHtml,
				com.alibaba.fastjson2.JSON.toJSONString(context.getNodeTimings()));
		// 数据出口落库（幂等写入）先于 checkpoint 推进，续跑不重复写已落数据
		if (executionOutputService != null) {
			executionOutputService.saveOutputs(recordId, flowId, context.getOutputs());
		}
		// 失败/被停止且有流程 XML：保存 checkpoint 供续跑
		if (!success && checkpointService != null && flowXml != null) {
			checkpointService.save(recordId, flowId, flowName, flowXml, context, errorMessage);
		}
		if (webhookEventService != null) {
			webhookEventService.publishExecutionFinished(recordId, flowId, flowName, status,
					context.getOutputs().size(), category);
		}
		// 执行 finish 后评估告警规则（窗口统计包含本次执行）；评估失败不影响执行结果
		evaluateAlerts(flowId, flowName);
	}

	private void evaluateAlerts(String flowId, String flowName) {
		if (alertService == null) {
			return;
		}
		try {
			alertService.evaluate(flowId, flowName);
		} catch (Exception e) {
			// AlertService 内部已兜底，这里再防一层，绝不影响流程执行
		}
	}

	/** 节点进度事件回调兜底：回调异常不影响节点执行 */
	private static void fireNodeEvent(GitleeContext context, String type, GitleeNode node,
			Map<String, Object> variables) {
		try {
			context.nodeEvent(type, node, variables);
		} catch (Exception e) {
			// 忽略事件回调异常
		}
	}

	private void executeRoot(GitleeNode root, GitleeContext context, Map<String, Object> variables) {
		int nThreads = clampThreads(
				NumberUtils.toInt(root.getStringJsonValue(ShapeExecutor.THREAD_COUNT), 8));
		ThreadPool pool = ThreadPool.create(nThreads, queueCapacity);
		context.setRootNode(root);
		context.setThreadPool(pool);
		if (listeners != null) {
			listeners.forEach(listener -> listener.beforeStart(context));
		}
		try {
			executeNode(pool, null, root, context, variables);
			pool.shutdown();
		} finally {
			if (listeners != null) {
				listeners.forEach(listener -> listener.afterEnd(context));
			}
			ExpressionHolder.remove();
		}
	}

	public void execute(int nThreads, GitleeNode fromNode, GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		ThreadPool pool = ThreadPool.create(clampThreads(nThreads), queueCapacity);
		context.setThreadPool(pool);
		executeNode(pool, fromNode, node, context, variables);
		pool.shutdown();
	}

	private void executeaNextNodes(ThreadPool pool, GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		List<GitleeNode> nextNodes = node.getNextNodes();
		if (nextNodes != null) {
			for (GitleeNode nextNode : nextNodes) {
				executeNode(pool, node, nextNode, context, variables);
			}
		}
	}

	public void executeNode(ThreadPool pool, GitleeNode fromNode, GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String shape = node.getStringJsonValue("shape");
		if (StringUtils.isBlank(shape)) {
			executeaNextNodes(pool, node, context, variables);
			return;
		}
		if (!executeCondition(fromNode, node, context, variables)) {
			return;
		}
		context.debug("执行节点[{}:{}]", node.getNodeName(), node.getNodeId());
		int loopCount = 1;
		String loopCountStr = node.getStringJsonValue(ShapeExecutor.LOOP_COUNT);
		if (StringUtils.isNotBlank(loopCountStr)) {
			Object result = engine.execute(loopCountStr, variables);
			if (result != null) {
				context.debug("获取循环次数{}={}", loopCountStr, result);
				try {
					loopCount = Integer.valueOf(result.toString());
				} catch (NumberFormatException e) {
					loopCount = 0;
				}
			}
		}
		if (loopCount > 0 && context.getRunLimit() > 0 && loopCount > context.getRunLimit()) {
			context.info("试跑限量：节点[{}]循环次数 {} 截断为 {}", node.getNodeName(), loopCount, context.getRunLimit());
			loopCount = context.getRunLimit();
		}
		if (loopCount > 0) {
			String loopVariableName = node.getStringJsonValue(ShapeExecutor.LOOP_VARIABLE_NAME);
			ShapeExecutor executor = executorMap.get(shape);
			if (executor == null) {
				fireNodeEvent(context, "nodeError", node, variables);
				context.addError("未知节点类型 shape=" + shape + "，节点[" + node.getNodeName() + ":" + node.getNodeId() + "]");
				context.error("未知节点类型 shape={}，节点[{}:{}]", shape, node.getNodeName(), node.getNodeId());
				return;
			}
			int loopStart = 0;
			Integer resumeStart = context.getResumeLoopStart().remove(node.getNodeId());
			if (resumeStart != null && resumeStart > 0 && resumeStart < loopCount) {
				loopStart = resumeStart;
				context.info("续跑节点[{}]从循环下标 {} 继续（共 {} 次）", node.getNodeName(), loopStart, loopCount);
			}
			final int totalLoopCount = loopCount;
			for (int i = loopStart; i < loopCount; i++) {
				final int loopIndex = i;
				if (context.isRunning()) {
					// 存入下标变量
					Map<String, Object> nVariables = Maps.add(variables, loopVariableName, loopIndex);
					Runnable runnable = () -> {
						context.awaitIfPaused();
						if (context.isRunning()) {
							try {
								ExpressionHolder.setVariables(nVariables);
								context.recordNodeStart(node, nVariables, loopIndex, totalLoopCount);
								fireNodeEvent(context, "nodeStart", node, nVariables);
								long nodeStartMs = System.currentTimeMillis();
								try {
									executeWithRetry(executor, node, context, nVariables);
								} catch (Exception timingError) {
									context.addNodeTiming(node, System.currentTimeMillis() - nodeStartMs, false);
									throw timingError;
								}
								context.addNodeTiming(node, System.currentTimeMillis() - nodeStartMs, true);
								nVariables.put("ex", null);
								context.recordNodeSuccess(node);
								fireNodeEvent(context, "nodeEnd", node, nVariables);
							} catch (Exception e) {
								nVariables.put("ex", e);
								context.recordNodeFailure(node, nVariables, e);
								context.recordNodeFailureEntry(node, loopIndex, e);
								checkFailureRate(context, node);
								fireNodeEvent(context, "nodeError", node, nVariables);
								context.addError("节点[" + node.getNodeName() + ":" + node.getNodeId() + "]执行出错: " + describe(e));
								context.error("执行节点[{}:{}]出错,异常信息：{}", node.getNodeName(), node.getNodeId(), e);
							} finally {
								context.debug("执行节点[{}:{}]完毕", node.getNodeName(), node.getNodeId());
								// 递归执行下一级
								executeaNextNodes(pool, node, context, nVariables);
							}
						}
					};
					if (executor.isThread()) {
						pool.submit(runnable);
					} else {
						runnable.run();
					}
				}
			}
		}
	}

	/**
	 * 节点级失败重试：节点属性 retry-count（额外重试次数，默认0，上限10）、
	 * retry-interval-ms（间隔毫秒，默认1000，指数退避 x2 + jitter，上限30s）。
	 * 仅 network/timeout/rate_limit/5xx/408/429 可重试；config/auth/选择器无匹配不重试。
	 * 响应头 Retry-After（秒）优先于退避间隔（上限30s）。
	 */
	private void executeWithRetry(ShapeExecutor executor, GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		int retryCount = Math.min(10, Math.max(0, NumberUtils.toInt(node.getStringJsonValue("retry-count"), 0)));
		long interval = Math.max(0, NumberUtils.toLong(node.getStringJsonValue("retry-interval-ms"), 1000L));
		RuntimeException last = null;
		for (int attempt = 0; attempt <= retryCount; attempt++) {
			try {
				executor.execute(node, context, variables);
				return;
			} catch (RuntimeException e) {
				last = e;
				if (attempt >= retryCount) break;
				if (!isRetryable(e, variables)) {
					context.info("节点[{}]失败不可重试（config/auth/选择器类）: {}", node.getNodeName(), describe(e));
					break;
				}
				long sleep = retryAfterMs(variables);
				if (sleep < 0) {
					long backoff = Math.min(30000L, interval * (1L << Math.min(attempt, 5)));
					long jitter = backoff <= 0 ? 0 : java.util.concurrent.ThreadLocalRandom.current().nextLong(backoff / 4 + 1);
					sleep = backoff + jitter;
				}
				sleep = Math.min(30000L, sleep);
				context.info("节点[{}]第{}次执行失败，{}ms 后重试（{}/{}）: {}",
						node.getNodeName(), attempt + 1, sleep, attempt + 1, retryCount, describe(e));
				try { Thread.sleep(sleep); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
			}
		}
		throw last;
	}

	/** 可重试判定：network/timeout/rate_limit 或状态码 5xx/408/429 */
	static boolean isRetryable(Throwable error, Map<String, Object> variables) {
		Object[] snapshot = VariableCodec.respSnapshot(variables);
		Integer status = (Integer) snapshot[0];
		if (status != null && (status >= 500 || status == 408 || status == 429)) {
			return true;
		}
		String category = FailureClassifier.classify(error, status, (String) snapshot[1]);
		String code = FailureClassifier.detailedCode(category, error, status);
		return "network".equals(code) || "timeout".equals(code) || "rate_limit".equals(code);
	}

	/** Retry-After 响应头（秒）-> 毫秒；无/不合法返回 -1 */
	static long retryAfterMs(Map<String, Object> variables) {
		try {
			Object resp = variables == null ? null : variables.get("resp");
			if (resp instanceof org.gitlee.flow.io.GitleeResponse response) {
				Map<String, String> headers = response.getHeaders();
				if (headers != null) {
					for (Map.Entry<String, String> entry : headers.entrySet()) {
						if ("retry-after".equalsIgnoreCase(entry.getKey())) {
							return Math.max(0, Long.parseLong(entry.getValue().trim()) * 1000L);
						}
					}
				}
			}
		} catch (Exception ignored) {
		}
		return -1;
	}

	/** 失败率停批：样本数达下限且失败率超阈值时停止整批（context.running=false） */
	private void checkFailureRate(GitleeContext context, GitleeNode node) {
		if (context.isDebugMode()) return;
		double threshold = failureRateThreshold;
		int minSamples = failureRateMinSamples;
		try {
			if (context.getRootNode() != null) {
				String t = context.getRootNode().getStringJsonValue("failure-rate-threshold");
				if (StringUtils.isNotBlank(t)) threshold = Double.parseDouble(t);
				String m = context.getRootNode().getStringJsonValue("failure-rate-min-samples");
				if (StringUtils.isNotBlank(m)) minSamples = Integer.parseInt(m);
			}
		} catch (Exception ignored) {
		}
		if (threshold <= 0 || threshold > 1) return;
		int total = context.getSuccessCount() + context.getFailureCount();
		if (total >= Math.max(1, minSamples) && total > 0
				&& (double) context.getFailureCount() / total > threshold) {
			context.error("失败率 {}/{} 超过阈值 {}，停止本批执行", context.getFailureCount(), total, threshold);
			context.addError("失败率超阈值停批: " + context.getFailureCount() + "/" + total);
			context.setRunning(false);
		}
	}


	/* ================= 单节点调试（隔离：不落执行记录/输出/告警，去重只模拟） ================= */

	/**
	 * 单节点调试：给定流程 XML（可为未保存草稿）+ 节点 id + 输入变量，试运行该节点。
	 * inputMode: manual=用传入变量；empty=空变量；upstream_sample=先顺序试跑上游链采样产出输入再跑目标节点。
	 * sampleLimit 默认10上限100，控制输出预览行数。debugId 用于取消。
	 * 返回输入/输出变量、输出预览+schema、耗时、日志、失败归因（粗+细+建议）、失败快照。
	 */
	public Map<String, Object> debugNode(String xml, String nodeId, Map<String, Object> inputVariables,
			String inputMode, Integer sampleLimit, String debugId) {
		Map<String, Object> result = new java.util.LinkedHashMap<>();
		int limit = sampleLimit == null ? 10 : Math.min(100, Math.max(1, sampleLimit));
		String mode = StringUtils.isBlank(inputMode) ? "manual" : inputMode.trim();
		result.put("debugId", debugId);
		result.put("inputMode", mode);
		result.put("sampleLimit", limit);
		result.put("isolated", true);
		if (!debugSemaphore.tryAcquire()) {
			result.put("success", false);
			result.put("status", "BUSY");
			result.put("error", "调试并发已达上限（" + Math.max(1, debugMaxConcurrent) + "），稍后再试");
			result.put("errorCode", "internal");
			return result;
		}
		long startMs = System.currentTimeMillis();
		List<Map<String, Object>> logs = Collections.synchronizedList(new ArrayList<>());
		GitleeContext context = new GitleeContext() {
			@Override
			public void log(org.gitlee.flow.model.GitleeLog log) {
				if (logs.size() >= 200) return;
				Map<String, Object> item = new java.util.LinkedHashMap<>();
				item.put("level", log.getLevel());
				String message = log.getMessage();
				if (log.getVariables() != null && !log.getVariables().isEmpty()) {
					String text = message == null ? "" : message;
					for (Object variable : log.getVariables()) {
						String value = VariableCodec.truncate(String.valueOf(variable), 500);
						text = text.contains("{}") ? text.replaceFirst("\\{\\}", java.util.regex.Matcher.quoteReplacement(value))
								: text + " " + value;
					}
					message = text;
				}
				item.put("message", VariableCodec.truncate(message, 1000));
				logs.add(item);
			}
		};
		context.setDebugMode(true);
		if (debugId != null) {
			debugContexts.put(debugId, context);
			debugThreads.put(debugId, Thread.currentThread());
		}
		Map<String, Object> variables = new HashMap<>();
		Throwable failure = null;
		String failedStage = null;
		try {
			GitleeNode root = GitleeFlowUtils.loadXMLFromString(xml);
			context.setRootNode(root);
			GitleeNode target = findNode(root, nodeId);
			if (target == null) {
				throw new IllegalArgumentException("找不到节点 id=" + nodeId);
			}
			String shape = target.getStringJsonValue("shape");
			result.put("nodeId", target.getNodeId());
			result.put("nodeName", target.getNodeName());
			result.put("shape", shape);
			if (List.of("webhook", "export", "executeSql", "process").contains(String.valueOf(shape))) {
				result.put("sideEffectWarning", "该节点类型调试时会真实执行其副作用（发送/写文件/写库/子流程），输出与去重已隔离");
			}
			if ("empty".equals(mode)) {
				variables = new HashMap<>();
			} else {
				variables = new HashMap<>(VariableCodec.prepareInputVariables(inputVariables));
			}
			if ("upstream_sample".equals(mode)) {
				failedStage = "upstream";
				List<GitleeNode> upstream = upstreamChain(root, target);
				result.put("upstreamNodes", upstream.stream().map(n -> n.getNodeName() + ":" + n.getNodeId()).toList());
				for (GitleeNode upstreamNode : upstream) {
					if (!context.isRunning()) throw new IllegalStateException("调试已取消");
					executeSingleForDebug(upstreamNode, context, variables);
				}
				failedStage = null;
			}
			result.put("inputVariables", VariableCodec.sanitizeVariables(variables));
			// 目标节点执行一次（循环节点只跑一轮，循环变量取输入值或 0）
			String loopVariableName = target.getStringJsonValue(ShapeExecutor.LOOP_VARIABLE_NAME);
			if (StringUtils.isNotBlank(loopVariableName) && !variables.containsKey(loopVariableName)) {
				variables.put(loopVariableName, 0);
			}
			executeSingleForDebug(target, context, variables);
			result.put("success", context.isRunning());
			result.put("status", context.isRunning() ? "SUCCESS" : "CANCELLED");
		} catch (Throwable e) {
			failure = e;
			result.put("success", false);
			result.put("status", context.isRunning() ? "FAILED" : "CANCELLED");
			if (failedStage != null) result.put("failedStage", failedStage);
			result.putIfAbsent("inputVariables", VariableCodec.sanitizeVariables(variables));
		} finally {
			if (debugId != null) {
				debugContexts.remove(debugId);
				debugThreads.remove(debugId);
			}
			debugSemaphore.release();
			Thread.interrupted(); // 清除取消中断标记，避免污染调用线程
		}
		result.put("durationMs", System.currentTimeMillis() - startMs);
		result.put("outputVariables", VariableCodec.sanitizeVariables(variables));
		// 输出预览 + schema/空值率
		List<Map<String, Object>> previewRows = new ArrayList<>();
		for (GitleeOutput output : context.getOutputs()) {
			previewRows.add(ExecutionOutputService.rowData(output));
		}
		result.put("outputCount", previewRows.size());
		result.put("previewRows", previewRows.subList(0, Math.min(limit, previewRows.size())));
		result.put("schema", schemaOf(previewRows));
		result.put("logs", new ArrayList<>(logs));
		Object[] snapshot = VariableCodec.respSnapshot(variables);
		result.put("statusCode", snapshot[0]);
		if (failure != null) {
			String category = "upstream".equals(failedStage) ? FailureClassifier.OTHER
					: FailureClassifier.classify(failure, (Integer) snapshot[0], (String) snapshot[1]);
			String code = "upstream".equals(failedStage) ? "upstream"
					: FailureClassifier.detailedCode(category, failure, (Integer) snapshot[0]);
			result.put("error", describe(failure));
			result.put("failureCategory", category);
			result.put("failureCategoryLabel", FailureClassifier.label(category));
			result.put("errorCode", code);
			result.put("suggestion", FailureClassifier.suggestion(code));
			result.put("snapshotHtml", snapshot[1]);
		}
		return result;
	}

	private void executeSingleForDebug(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String shape = node.getStringJsonValue("shape");
		if (StringUtils.isBlank(shape) || "start".equals(shape)) {
			return;
		}
		ShapeExecutor executor = executorMap.get(shape);
		if (executor == null) {
			throw new IllegalArgumentException("未知节点类型 shape=" + shape);
		}
		ExpressionHolder.setVariables(variables);
		try {
			executeWithRetry(executor, node, context, variables);
		} finally {
			ExpressionHolder.remove();
		}
	}

	/** 预览 schema：字段名/类型/空值率/样本值 */
	static List<Map<String, Object>> schemaOf(List<Map<String, Object>> rows) {
		Map<String, List<Object>> byField = new java.util.LinkedHashMap<>();
		for (Map<String, Object> row : rows) {
			for (Map.Entry<String, Object> entry : row.entrySet()) {
				byField.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).add(entry.getValue());
			}
		}
		List<Map<String, Object>> schema = new ArrayList<>();
		for (Map.Entry<String, List<Object>> entry : byField.entrySet()) {
			List<Object> values = entry.getValue();
			long empty = values.stream().filter(v -> v == null || "".equals(v)).count()
					+ (rows.size() - values.size());
			Object sample = values.stream().filter(v -> v != null && !"".equals(v)).findFirst().orElse(null);
			Map<String, Object> field = new java.util.LinkedHashMap<>();
			field.put("name", entry.getKey());
			field.put("type", sample == null ? "null" : sample.getClass().getSimpleName());
			field.put("emptyRate", rows.isEmpty() ? 0 : Math.round(empty * 10000.0 / rows.size()) / 10000.0);
			field.put("sample", VariableCodec.sanitize(sample, 0));
			schema.add(field);
		}
		return schema;
	}

	/** 图中按 id 找节点（BFS，防环） */
	public static GitleeNode findNode(GitleeNode root, String nodeId) {
		if (root == null || nodeId == null) return null;
		java.util.Queue<GitleeNode> queue = new java.util.ArrayDeque<>();
		java.util.Set<String> visited = new java.util.HashSet<>();
		queue.add(root);
		while (!queue.isEmpty()) {
			GitleeNode node = queue.poll();
			if (node.getNodeId() != null && !visited.add(node.getNodeId())) continue;
			if (nodeId.equals(node.getNodeId())) return node;
			if (node.getNextNodes() != null) queue.addAll(node.getNextNodes());
		}
		return null;
	}

	/** 上游链：目标的全部祖先按拓扑序（BFS 层序近似），不含目标与 start，上限 50 */
	static List<GitleeNode> upstreamChain(GitleeNode root, GitleeNode target) {
		Map<String, List<GitleeNode>> parents = new HashMap<>();
		Map<String, GitleeNode> byId = new HashMap<>();
		java.util.Queue<GitleeNode> queue = new java.util.ArrayDeque<>();
		java.util.Set<String> visited = new java.util.HashSet<>();
		queue.add(root);
		while (!queue.isEmpty()) {
			GitleeNode node = queue.poll();
			if (node.getNodeId() != null) {
				if (!visited.add(node.getNodeId())) continue;
				byId.put(node.getNodeId(), node);
			}
			if (node.getNextNodes() != null) {
				for (GitleeNode next : node.getNextNodes()) {
					if (next.getNodeId() != null && node.getNodeId() != null) {
						parents.computeIfAbsent(next.getNodeId(), k -> new ArrayList<>()).add(node);
					}
					queue.add(next);
				}
			}
		}
		java.util.Set<String> ancestors = new java.util.LinkedHashSet<>();
		java.util.Queue<String> stack = new java.util.ArrayDeque<>();
		stack.add(target.getNodeId());
		while (!stack.isEmpty()) {
			String id = stack.poll();
			for (GitleeNode parent : parents.getOrDefault(id, List.of())) {
				if (ancestors.add(parent.getNodeId())) stack.add(parent.getNodeId());
			}
		}
		// 拓扑排序（Kahn，边在祖先集合内）
		List<GitleeNode> ordered = new ArrayList<>();
		java.util.Set<String> remaining = new java.util.LinkedHashSet<>(ancestors);
		while (!remaining.isEmpty() && ordered.size() < 50) {
			String ready = null;
			for (String id : remaining) {
				boolean blocked = parents.getOrDefault(id, List.of()).stream()
						.anyMatch(parent -> remaining.contains(parent.getNodeId()));
				if (!blocked) { ready = id; break; }
			}
			if (ready == null) break; // 有环，剩余不执行
			remaining.remove(ready);
			GitleeNode node = byId.get(ready);
			if (node != null && !"start".equals(node.getStringJsonValue("shape"))
					&& StringUtils.isNotBlank(node.getStringJsonValue("shape"))) {
				ordered.add(node);
			}
		}
		return ordered;
	}

	/* ================= 断点续跑 ================= */

	/**
	 * 从 checkpoint 续跑。mode: from_failure=从失败节点带快照变量继续（默认，循环按游标续）；
	 * retry_failed_queue=逐个重跑失败队列节点；restart=从头带快照变量重跑。
	 * 幂等靠已有去重节点与输出幂等键。返回新执行记录 id 等信息。
	 */
	public Map<String, Object> resumeCheckpoint(ExecutionCheckpoint checkpoint, String mode) {
		Map<String, Object> result = new java.util.LinkedHashMap<>();
		String resumeMode = StringUtils.isBlank(mode) ? "from_failure" : mode.trim();
		result.put("mode", resumeMode);
		result.put("checkpointId", checkpoint.getId());
		String recordId = executionRecordService == null ? null
				: executionRecordService.start(checkpoint.getFlowId(), checkpoint.getFlowName(),
						ExecutionRecord.TRIGGER_RESUME);
		result.put("executionId", recordId);
		GitleeContext context = new GitleeContext();
		if (recordId != null) runningContexts.put(recordId, context);
		Map<String, Object> variables = VariableCodec.restoreVariables(checkpoint.getVariablesJson(),
				checkpoint.getSnapshotHtml(), checkpoint.getStatusCode());
		Exception thrown = null;
		try {
			GitleeNode root = GitleeFlowUtils.loadXMLFromString(checkpoint.getFlowXml());
			if ("restart".equals(resumeMode)) {
				executeRoot(root, context, variables);
			} else if ("retry_failed_queue".equals(resumeMode)) {
				context.setRootNode(root);
				List<Map<String, Object>> queue = parseFailedQueue(checkpoint.getFailedQueueJson());
				if (queue.isEmpty()) {
					queue = List.of(Map.of("nodeId", String.valueOf(checkpoint.getFailedNodeId())));
				}
				java.util.Set<String> done = new java.util.HashSet<>();
				for (Map<String, Object> entry : queue) {
					String nodeId = String.valueOf(entry.get("nodeId"));
					if (!done.add(nodeId)) continue;
					GitleeNode node = findNode(root, nodeId);
					if (node == null) continue;
					// 重跑失败节点及其下游
					int nThreads = clampThreads(NumberUtils.toInt(root.getStringJsonValue(ShapeExecutor.THREAD_COUNT), 8));
					ThreadPool pool = ThreadPool.create(nThreads, queueCapacity);
					context.setThreadPool(pool);
					try {
						executeNode(pool, null, node, context, new HashMap<>(variables));
						pool.shutdown();
					} finally {
						ExpressionHolder.remove();
					}
				}
			} else {
				GitleeNode failed = findNode(root, checkpoint.getFailedNodeId());
				if (failed == null) {
					throw new IllegalStateException("checkpoint 失败节点已不存在: " + checkpoint.getFailedNodeId());
				}
				// 循环游标：失败节点从记录的迭代下标继续
				Map<String, List<Integer>> progress = parseLoopProgress(checkpoint.getLoopProgressJson());
				List<Integer> pair = progress.get(checkpoint.getFailedNodeId());
				if (pair != null && !pair.isEmpty()) {
					context.getResumeLoopStart().put(checkpoint.getFailedNodeId(), pair.get(0));
				}
				context.setRootNode(root);
				int nThreads = clampThreads(NumberUtils.toInt(root.getStringJsonValue(ShapeExecutor.THREAD_COUNT), 8));
				ThreadPool pool = ThreadPool.create(nThreads, queueCapacity);
				context.setThreadPool(pool);
				if (listeners != null) listeners.forEach(listener -> listener.beforeStart(context));
				try {
					executeNode(pool, null, failed, context, variables);
					pool.shutdown();
				} finally {
					if (listeners != null) listeners.forEach(listener -> listener.afterEnd(context));
					ExpressionHolder.remove();
				}
			}
		} catch (Exception e) {
			thrown = e;
		} finally {
			if (recordId != null) runningContexts.remove(recordId);
		}
		finishRecord(recordId, context, thrown, checkpoint.getFlowId(), checkpoint.getFlowName(),
				checkpoint.getFlowXml());
		boolean success = thrown == null && context.getErrors().isEmpty() && context.isRunning();
		result.put("success", success);
		result.put("outputCount", context.getOutputs().size());
		result.put("errors", context.getErrors());
		if (thrown != null) result.put("error", describe(thrown));
		if (checkpointService != null && recordId != null) {
			checkpointService.markConsumed(checkpoint.getId(), recordId);
		}
		return result;
	}

	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> parseFailedQueue(String json) {
		if (StringUtils.isBlank(json)) return List.of();
		try {
			List<Map<String, Object>> parsed = com.alibaba.fastjson2.JSON.parseObject(json, List.class);
			return parsed == null ? List.of() : parsed;
		} catch (Exception e) {
			return List.of();
		}
	}

	@SuppressWarnings("unchecked")
	static Map<String, List<Integer>> parseLoopProgress(String json) {
		if (StringUtils.isBlank(json)) return Map.of();
		try {
			Map<String, List<Integer>> parsed = com.alibaba.fastjson2.JSON.parseObject(json, Map.class);
			return parsed == null ? Map.of() : parsed;
		} catch (Exception e) {
			return Map.of();
		}
	}

	private boolean executeCondition(GitleeNode fromNode, GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		if (fromNode != null) {
			String condition = node.getCondition(fromNode.getNodeId());
			if (StringUtils.isNotBlank(condition)) { // 判断是否有条件
				Object result = null;
				try {
					result = engine.execute(condition, variables);
				} catch (Exception e) {
					context.error("判断{}出错,异常信息：{}", condition, e);
				}
				if (result != null) {
					boolean isContinue = "true".equals(result) || Objects.equals(result, true);
					context.debug("判断{}={}", condition, isContinue);
					return isContinue;
				}
				return false;
			}
		}
		return true;
	}
}

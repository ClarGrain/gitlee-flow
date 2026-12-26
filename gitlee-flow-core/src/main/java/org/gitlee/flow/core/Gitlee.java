package org.gitlee.flow.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.ExpressionHolder;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.ExecutionRecordService;
import org.gitlee.flow.core.utils.GitleeFlowUtils;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.listener.GitleeListener;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.GitleeOutput;
import org.gitlee.flow.utils.Maps;
import org.gitlee.flow.utils.ThreadPool;
import org.springframework.beans.factory.annotation.Autowired;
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

	private static Map<String, ShapeExecutor> executorMap = new HashMap<String, ShapeExecutor>();

	@PostConstruct
	private void init() {
		executorMap = executors.stream().collect(Collectors.toMap(ShapeExecutor::supportShape, v -> v));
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
		try {
			GitleeNode root = GitleeFlowUtils.loadXMLFromString(gitleeFlow.getXml());
			executeRoot(root, context, variables);
		} catch (Exception e) {
			finishRecord(recordId, context, e);
			throw e;
		}
		finishRecord(recordId, context, null);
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
			finishRecord(recordId, context, e);
			throw e;
		}
		finishRecord(recordId, context, null);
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

	private void finishRecord(String recordId, GitleeContext context, Exception thrown) {
		if (executionRecordService == null || recordId == null) {
			return;
		}
		List<String> errors = context.getErrors();
		boolean success = thrown == null && errors.isEmpty();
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
			errorMessage = sb.toString();
		}
		executionRecordService.finish(recordId, success, context.getOutputs().size(), errorMessage);
	}

	private void executeRoot(GitleeNode root, GitleeContext context, Map<String, Object> variables) {
		int nThreads = NumberUtils.toInt(root.getStringJsonValue(ShapeExecutor.THREAD_COUNT), 8);
		ThreadPool pool = ThreadPool.create(nThreads);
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
		ThreadPool pool = ThreadPool.create(nThreads);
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
		if (loopCount > 0) {
			String loopVariableName = node.getStringJsonValue(ShapeExecutor.LOOP_VARIABLE_NAME);
			ShapeExecutor executor = executorMap.get(shape);
			if (executor == null) {
				context.addError("未知节点类型 shape=" + shape + "，节点[" + node.getNodeName() + ":" + node.getNodeId() + "]");
				context.error("未知节点类型 shape={}，节点[{}:{}]", shape, node.getNodeName(), node.getNodeId());
				return;
			}
			for (int i = 0; i < loopCount; i++) {
				if (context.isRunning()) {
					// 存入下标变量
					Map<String, Object> nVariables = Maps.add(variables, loopVariableName, i);
					Runnable runnable = () -> {
						if (context.isRunning()) {
							try {
								ExpressionHolder.setVariables(nVariables);
								executor.execute(node, context, nVariables);
								nVariables.put("ex", null);
							} catch (Exception e) {
								nVariables.put("ex", e);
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
	 * retry-interval-ms（间隔毫秒，默认1000，指数退避 x2，上限30s）。全部节点通用。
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
				long sleep = Math.min(30000L, interval * (1L << Math.min(attempt, 5)));
				context.info("节点[{}]第{}次执行失败，{}ms 后重试（{}/{}）: {}",
						node.getNodeName(), attempt + 1, sleep, attempt + 1, retryCount, describe(e));
				try { Thread.sleep(sleep); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
			}
		}
		throw last;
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

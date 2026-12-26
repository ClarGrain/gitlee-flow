package org.gitlee.flow.core.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.AlertRecord;
import org.gitlee.flow.core.model.AlertRule;
import org.gitlee.flow.core.repository.AlertRecordRepository;
import org.gitlee.flow.core.repository.AlertRuleRepository;
import org.gitlee.flow.core.repository.ExecutionRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSONObject;

/**
 * 告警中心：规则维护、告警记录查询/确认、执行完成后的规则评估与 webhook 通知。
 *
 * 评估时机：Gitlee.finishRecord 在执行历史落库（finish）之后调用 {@link #evaluate}，
 * 因此窗口统计包含刚完成的这次执行。评估/通知失败只告警，绝不影响流程执行结果。
 * 规则 flowId 为空=全部流程：FAILURE_RATE 按全部流程聚合窗口统计，
 * CONSECUTIVE_FAILURES 按当前流程的最近连续失败判定；告警记录的 flowId 记当前流程，
 * 冷却按「同规则 + 同流程」判断。
 */
@Service
public class AlertService {

	private static final Logger log = LoggerFactory.getLogger(AlertService.class);

	private static final int DEFAULT_WINDOW_MINUTES = 60;
	private static final int DEFAULT_MIN_SAMPLES = 1;
	private static final int DEFAULT_COOLDOWN_MINUTES = 60;
	private static final int MAX_CONSECUTIVE_LOOKBACK = 1000;

	/** webhook 异步通知线程池（守护线程，短超时，失败只记 notified=0） */
	private static final ExecutorService WEBHOOK_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
		Thread thread = new Thread(runnable, "gitlee-alert-webhook");
		thread.setDaemon(true);
		return thread;
	});

	private final AlertRuleRepository ruleRepository;
	private final AlertRecordRepository recordRepository;
	private final ExecutionRecordRepository executionRepository;

	public AlertService(AlertRuleRepository ruleRepository, AlertRecordRepository recordRepository,
			ExecutionRecordRepository executionRepository) {
		this.ruleRepository = ruleRepository;
		this.recordRepository = recordRepository;
		this.executionRepository = executionRepository;
	}

	// ---------- 规则维护 ----------

	public List<AlertRule> listRules() {
		return ruleRepository.findAllByOrderByCreateDateAsc();
	}

	/**
	 * 新增/修改规则。id 为空新增；id 非空修改（不存在抛 IllegalArgumentException）。
	 * 缺省值：type=FAILURE_RATE、windowMinutes=60、minSamples=1、cooldownMinutes=60、enabled='1'。
	 */
	public AlertRule saveRule(String id, String name, String flowId, String type, Double threshold,
			Integer windowMinutes, Integer minSamples, String webhookUrl, String enabled,
			Integer cooldownMinutes) {
		if (StringUtils.isBlank(name)) {
			throw new IllegalArgumentException("告警规则名称不能为空");
		}
		String ruleType = StringUtils.defaultIfBlank(StringUtils.trimToNull(type),
				AlertRule.TYPE_FAILURE_RATE);
		if (!AlertRule.TYPE_FAILURE_RATE.equals(ruleType)
				&& !AlertRule.TYPE_CONSECUTIVE_FAILURES.equals(ruleType)) {
			throw new IllegalArgumentException("告警类型只能是 FAILURE_RATE 或 CONSECUTIVE_FAILURES: " + type);
		}
		if (threshold == null) {
			throw new IllegalArgumentException("告警阈值 threshold 不能为空");
		}
		AlertRule rule;
		if (StringUtils.isBlank(id)) {
			rule = new AlertRule();
			rule.setId(UUID.randomUUID().toString().replace("-", ""));
			rule.setCreateDate(new Date());
		} else {
			rule = ruleRepository.findById(id.trim())
					.orElseThrow(() -> new IllegalArgumentException("告警规则不存在: " + id));
		}
		rule.setName(StringUtils.abbreviate(name.trim(), 128));
		rule.setFlowId(StringUtils.trimToNull(flowId));
		rule.setType(ruleType);
		rule.setThreshold(threshold);
		rule.setWindowMinutes(windowMinutes == null || windowMinutes <= 0
				? DEFAULT_WINDOW_MINUTES : windowMinutes);
		rule.setMinSamples(minSamples == null || minSamples <= 0 ? DEFAULT_MIN_SAMPLES : minSamples);
		rule.setWebhookUrl(StringUtils.abbreviate(StringUtils.trimToNull(webhookUrl), 512));
		rule.setEnabled(normalizeEnabled(enabled));
		rule.setCooldownMinutes(cooldownMinutes == null ? DEFAULT_COOLDOWN_MINUTES
				: Math.max(0, cooldownMinutes));
		return ruleRepository.save(rule);
	}

	public void removeRule(String id) {
		if (StringUtils.isNotBlank(id)) {
			ruleRepository.deleteById(id.trim());
		}
	}

	// ---------- 告警记录 ----------

	public Page<AlertRecord> listRecords(String status, int page, int size) {
		return recordRepository.search(StringUtils.trimToNull(status),
				PageRequest.of(Math.max(0, page - 1), Math.min(200, Math.max(1, size))));
	}

	/** 确认告警（status 置 ACK）；不存在返回 null */
	public AlertRecord ackRecord(String id) {
		if (StringUtils.isBlank(id)) {
			return null;
		}
		return recordRepository.findById(id.trim()).map(record -> {
			record.setStatus(AlertRecord.STATUS_ACK);
			return recordRepository.save(record);
		}).orElse(null);
	}

	/** {openCount, todayCount, latest:[最多5条]} */
	public Map<String, Object> summary() {
		Map<String, Object> result = dashboardSummary();
		result.put("latest", recordRepository.findTop5ByOrderByCreateDateDesc());
		return result;
	}

	/** {openCount, todayCount}（仪表盘 alerts 字段） */
	public Map<String, Object> dashboardSummary() {
		ZoneId zone = ZoneId.systemDefault();
		Date todayStart = Date.from(LocalDate.now(zone).atStartOfDay(zone).toInstant());
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("openCount", recordRepository.countByStatus(AlertRecord.STATUS_OPEN));
		result.put("todayCount", recordRepository.countByCreateDateGreaterThanEqual(todayStart));
		return result;
	}

	// ---------- 执行完成后评估 ----------

	/**
	 * 评估全部启用且匹配当前流程的规则，触发则落告警记录并异步通知 webhook。
	 * synchronized 串行化评估，避免并发 finish 时冷却判断竞态重复生成（单实例内）。
	 * 任何异常只告警不抛出。
	 */
	public synchronized void evaluate(String flowId, String flowName) {
		try {
			List<AlertRule> rules = ruleRepository.findByEnabledOrderByCreateDateAsc("1");
			Date now = new Date();
			for (AlertRule rule : rules) {
				try {
					if (StringUtils.isNotBlank(rule.getFlowId())
							&& !rule.getFlowId().equals(flowId)) {
						continue;
					}
					evaluateRule(rule, flowId, flowName, now);
				} catch (Exception e) {
					log.warn("告警规则评估失败（不影响流程执行）rule={}: {}", rule.getName(), e.getMessage());
				}
			}
		} catch (Exception e) {
			log.warn("告警评估失败（不影响流程执行）: {}", e.getMessage());
		}
	}

	private void evaluateRule(AlertRule rule, String flowId, String flowName, Date now) {
		String level;
		String message;
		if (AlertRule.TYPE_CONSECUTIVE_FAILURES.equals(rule.getType())) {
			if (StringUtils.isBlank(flowId)) {
				return; // 无流程 id（如编辑器测试）无法判定该流程连续失败
			}
			int lookback = (int) Math.min(MAX_CONSECUTIVE_LOOKBACK,
					Math.max(100, Math.ceil(rule.getThreshold() == null ? 0 : rule.getThreshold()) + 1));
			List<String> statuses = executionRepository.recentStatuses(flowId, PageRequest.of(0, lookback));
			int consecutive = AlertEvaluator.consecutiveFailures(statuses);
			if (!AlertEvaluator.shouldTriggerConsecutive(consecutive, rule.getThreshold())) {
				return;
			}
			level = AlertEvaluator.levelForConsecutive(consecutive, rule.getThreshold());
			message = String.format("流程[%s]最近连续失败 %d 次，达到阈值 %s 次",
					displayFlow(flowId, flowName), consecutive, trimNumber(rule.getThreshold()));
		} else {
			int window = rule.getWindowMinutes() == null || rule.getWindowMinutes() <= 0
					? DEFAULT_WINDOW_MINUTES : rule.getWindowMinutes();
			Date from = new Date(now.getTime() - window * 60_000L);
			// flowId 空=全部流程聚合；指定流程只统计该流程
			String statFlowId = StringUtils.trimToNull(rule.getFlowId());
			List<Object[]> rows = executionRepository.finishedStats(statFlowId, from);
			long finished = 0;
			long failed = 0;
			if (!rows.isEmpty() && rows.get(0) != null) {
				finished = rows.get(0)[0] == null ? 0 : ((Number) rows.get(0)[0]).longValue();
				failed = rows.get(0)[1] == null ? 0 : ((Number) rows.get(0)[1]).longValue();
			}
			if (!AlertEvaluator.shouldTriggerFailureRate(finished, failed, rule.getThreshold(),
					rule.getMinSamples())) {
				return;
			}
			double rate = AlertEvaluator.failureRatePercent(finished, failed);
			level = AlertEvaluator.levelForFailureRate(rate);
			message = String.format("流程[%s]最近 %d 分钟失败率 %.1f%%（已完成 %d 次，失败 %d 次），达到阈值 %s%%",
					displayFlow(flowId, flowName), window, rate, finished, failed,
					trimNumber(rule.getThreshold()));
		}
		// 冷却：同规则同流程冷却期内不重复生成
		boolean cooling = recordRepository.findLatest(rule.getId(), flowId)
				.map(latest -> AlertEvaluator.inCooldown(latest.getCreateDate(), now,
						rule.getCooldownMinutes()))
				.orElse(false);
		if (cooling) {
			return;
		}
		AlertRecord record = new AlertRecord();
		record.setId(UUID.randomUUID().toString().replace("-", ""));
		record.setRuleId(rule.getId());
		record.setRuleName(rule.getName());
		record.setFlowId(flowId);
		record.setFlowName(StringUtils.abbreviate(flowName, 128));
		record.setLevel(level);
		record.setMessage(StringUtils.abbreviate(message, 1024));
		record.setStatus(AlertRecord.STATUS_OPEN);
		record.setNotified("0");
		record.setCreateDate(now);
		recordRepository.save(record);
		log.info("告警触发 rule={} flow={} level={} {}", rule.getName(), flowId, level, message);
		notifyWebhook(rule, record);
	}

	/** 异步 POST webhook JSON（连接3s/请求5s 短超时）；成功(2xx)回填 notified='1'，失败保持 '0'，不抛异常 */
	private void notifyWebhook(AlertRule rule, AlertRecord record) {
		String url = StringUtils.trimToNull(rule.getWebhookUrl());
		if (url == null) {
			return;
		}
		WEBHOOK_EXECUTOR.submit(() -> {
			try {
				JSONObject body = new JSONObject();
				body.put("id", record.getId());
				body.put("ruleId", record.getRuleId());
				body.put("ruleName", record.getRuleName());
				body.put("flowId", record.getFlowId());
				body.put("flowName", record.getFlowName());
				body.put("level", record.getLevel());
				body.put("message", record.getMessage());
				body.put("status", record.getStatus());
				body.put("createDate", record.getCreateDate() == null ? null
						: record.getCreateDate().getTime());
				HttpClient client = HttpClient.newBuilder()
						.connectTimeout(Duration.ofSeconds(3))
						.build();
				HttpRequest request = HttpRequest.newBuilder(URI.create(url))
						.timeout(Duration.ofSeconds(5))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString(body.toJSONString()))
						.build();
				HttpResponse<String> response = client.send(request,
						HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() >= 200 && response.statusCode() < 300) {
					recordRepository.findById(record.getId()).ifPresent(saved -> {
						saved.setNotified("1");
						recordRepository.save(saved);
					});
				} else {
					log.warn("告警 webhook 通知失败 rule={} status={}", rule.getName(),
							response.statusCode());
				}
			} catch (Exception e) {
				log.warn("告警 webhook 通知失败 rule={}: {}", rule.getName(), e.getMessage());
			}
		});
	}

	private static String normalizeEnabled(String enabled) {
		if (enabled == null) {
			return "1";
		}
		String value = enabled.trim();
		return ("0".equals(value) || "false".equalsIgnoreCase(value)) ? "0" : "1";
	}

	private static String displayFlow(String flowId, String flowName) {
		if (StringUtils.isNotBlank(flowName)) {
			return flowName;
		}
		return StringUtils.defaultIfBlank(flowId, "全部");
	}

	private static String trimNumber(Double value) {
		if (value == null) {
			return "";
		}
		if (value == Math.floor(value)) {
			return String.valueOf(value.longValue());
		}
		return String.valueOf(value);
	}

}

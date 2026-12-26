package org.gitlee.flow.core.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.AlertRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.model.SelectorHealthRecord;
import org.gitlee.flow.core.repository.AlertRecordRepository;
import org.gitlee.flow.core.repository.GitleeFlowRepository;
import org.gitlee.flow.core.repository.SelectorHealthRecordRepository;
import org.gitlee.flow.core.service.SelectorHealthEvaluator.FlowSelectors;
import org.gitlee.flow.core.service.SelectorHealthEvaluator.SelectorRef;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 选择器健康检查：定时/手动抓取流程首个请求（或渲染）节点页面，统计流程内各选择器匹配数，
 * 与历史基线（最近 5 次有效匹配数中位数）对比；0 匹配或骤降（默认跌幅 >=50% 且基线>=5）
 * 生成告警中心记录（ruleId=selector-health）待人工确认，绝不自动修改流程。
 * 每次检查逐选择器落 sp_selector_health_record 历史；同流程同选择器冷却期内复用未确认告警不重复生成。
 *
 * 配置（application.properties 可选覆盖）：
 * gitlee.selector-health.enabled=true 定时检查开关（手动检查不受影响）
 * gitlee.selector-health.interval-minutes=360 定时检查间隔
 * gitlee.selector-health.drop-ratio=0.5 骤降跌幅阈值（0~1）
 * gitlee.selector-health.min-baseline=5 骤降判定最小基线
 * gitlee.selector-health.cooldown-minutes=360 同选择器告警冷却
 * gitlee.selector-health.timeout-ms=10000 单页抓取超时
 * 检查只发一次 GET（携带节点请求头含登录态 Cookie，不落库不打日志），流程间间隔 200ms 限速；
 * 渲染节点页面按静态 HTML 检查，JS 渲染后才出现的元素可能误报，确认时请结合选择器测试。
 */
@Service
public class SelectorHealthService {

	private static final Logger log = LoggerFactory.getLogger(SelectorHealthService.class);

	public static final String ALERT_RULE_ID = "selector-health";
	public static final String ALERT_RULE_NAME = "选择器健康检查";
	private static final int BASELINE_SAMPLES = 5;
	private static final Set<String> RESTRICTED_HEADERS = Set.of(
			"host", "content-length", "connection", "expect", "upgrade");

	private final GitleeFlowRepository flowRepository;
	private final SelectorHealthRecordRepository healthRepository;
	private final AlertRecordRepository alertRepository;

	@Value("${gitlee.selector-health.enabled:true}")
	private boolean scheduledEnabled;
	@Value("${gitlee.selector-health.interval-minutes:360}")
	private int intervalMinutes;
	@Value("${gitlee.selector-health.drop-ratio:0.5}")
	private double dropRatio;
	@Value("${gitlee.selector-health.min-baseline:5}")
	private int minBaseline;
	@Value("${gitlee.selector-health.cooldown-minutes:360}")
	private int cooldownMinutes;
	@Value("${gitlee.selector-health.timeout-ms:10000}")
	private int timeoutMs;

	/** 登录态凭据解析（节点 credential 引用）；不可用时带凭据的流程检查记 ERROR */
	@Autowired(required = false)
	private CredentialService credentialService;

	private volatile long lastScheduledRun = 0L;

	public SelectorHealthService(GitleeFlowRepository flowRepository,
			SelectorHealthRecordRepository healthRepository,
			AlertRecordRepository alertRepository) {
		this.flowRepository = flowRepository;
		this.healthRepository = healthRepository;
		this.alertRepository = alertRepository;
	}

	// ---------- 定时检查 ----------

	/** 每分钟醒一次，按 interval-minutes 门控实际执行（配置改间隔无需改注解） */
	@Scheduled(fixedDelay = 60_000L, initialDelay = 120_000L)
	public void scheduledCheck() {
		if (!scheduledEnabled) {
			return;
		}
		long now = System.currentTimeMillis();
		long intervalMs = Math.max(1, intervalMinutes) * 60_000L;
		if (lastScheduledRun != 0L && now - lastScheduledRun < intervalMs) {
			return;
		}
		lastScheduledRun = now;
		try {
			Map<String, Object> summary = checkAll(SelectorHealthRecord.TRIGGER_SCHEDULED);
			log.info("选择器健康定时检查完成 {}", summary);
		} catch (Exception e) {
			log.warn("选择器健康定时检查失败: {}", e.getMessage());
		}
	}

	// ---------- 手动/批量检查 ----------

	/** 检查全部含选择器的流程；返回 {flows, selectors, ok, zero, drop, error, skipped, alerts} */
	public synchronized Map<String, Object> checkAll(String triggerType) {
		Map<String, Object> summary = new LinkedHashMap<>();
		int flows = 0, selectors = 0, ok = 0, zero = 0, drop = 0, error = 0, skipped = 0, alerts = 0;
		for (GitleeFlow flow : flowRepository.findAll()) {
			FlowSelectors parsed = SelectorHealthEvaluator.parseFlow(flow.getXml());
			if (parsed.selectors.isEmpty()) {
				continue;
			}
			flows++;
			for (SelectorHealthRecord record : checkFlowInternal(flow, parsed, triggerType)) {
				selectors++;
				switch (record.getStatus()) {
					case SelectorHealthRecord.STATUS_OK -> ok++;
					case SelectorHealthRecord.STATUS_ZERO -> zero++;
					case SelectorHealthRecord.STATUS_DROP -> drop++;
					case SelectorHealthRecord.STATUS_ERROR -> error++;
					default -> skipped++;
				}
				if (record.getAlertRecordId() != null) {
					alerts++;
				}
			}
			sleepQuietly(200L); // 流程间限速，避免对目标站突发请求
		}
		summary.put("flows", flows);
		summary.put("selectors", selectors);
		summary.put("ok", ok);
		summary.put("zero", zero);
		summary.put("drop", drop);
		summary.put("error", error);
		summary.put("skipped", skipped);
		summary.put("alerts", alerts);
		return summary;
	}

	/** 检查单个流程；流程不存在抛 IllegalArgumentException，无选择器返回空列表 */
	public synchronized List<SelectorHealthRecord> checkFlow(String flowId, String triggerType) {
		GitleeFlow flow = flowRepository.findById(StringUtils.trimToEmpty(flowId))
				.orElseThrow(() -> new IllegalArgumentException("流程不存在: " + flowId));
		return checkFlowInternal(flow, SelectorHealthEvaluator.parseFlow(flow.getXml()), triggerType);
	}

	private List<SelectorHealthRecord> checkFlowInternal(GitleeFlow flow, FlowSelectors parsed,
			String triggerType) {
		List<SelectorHealthRecord> records = new ArrayList<>();
		if (parsed.selectors.isEmpty()) {
			return records;
		}
		String trigger = SelectorHealthRecord.TRIGGER_SCHEDULED.equals(triggerType)
				? SelectorHealthRecord.TRIGGER_SCHEDULED : SelectorHealthRecord.TRIGGER_MANUAL;
		Document document = null;
		String fetchError = null;
		String skipReason = null;
		if (parsed.target == null) {
			skipReason = "流程没有可检查的请求/渲染节点 URL";
		} else if (parsed.target.url.contains("${")) {
			skipReason = "目标 URL 含参数表达式 " + parsed.target.url + "，请用参数化试跑/选择器测试人工验证";
		} else if (!parsed.target.url.startsWith("http://") && !parsed.target.url.startsWith("https://")) {
			skipReason = "目标 URL 不是 http(s): " + parsed.target.url;
		} else {
			try {
				document = fetch(parsed);
			} catch (Exception e) {
				fetchError = e.getMessage();
			}
		}
		for (SelectorRef ref : parsed.selectors) {
			SelectorHealthRecord record = new SelectorHealthRecord();
			record.setId(UUID.randomUUID().toString().replace("-", ""));
			record.setFlowId(flow.getId());
			record.setFlowName(StringUtils.abbreviate(flow.getName(), 128));
			record.setNodeId(StringUtils.abbreviate(ref.nodeId, 64));
			record.setNodeName(StringUtils.abbreviate(ref.nodeName, 128));
			record.setSelector(StringUtils.abbreviate(ref.selector, 512));
			record.setSelectorType(ref.type);
			record.setUrl(parsed.target == null ? null
					: StringUtils.abbreviate(parsed.target.url, 1024));
			record.setTriggerType(trigger);
			record.setCreateDate(new Date());
			Integer baseline = SelectorHealthEvaluator.baseline(healthRepository.recentMatchCounts(
					flow.getId(), record.getSelector(), PageRequest.of(0, BASELINE_SAMPLES)));
			record.setBaselineCount(baseline);
			if (skipReason != null) {
				record.setStatus(SelectorHealthRecord.STATUS_SKIPPED);
				record.setMessage(StringUtils.abbreviate(skipReason, 1024));
			} else if (fetchError != null) {
				record.setStatus(SelectorHealthRecord.STATUS_ERROR);
				record.setMessage(StringUtils.abbreviate("抓取目标页面失败: " + fetchError, 1024));
			} else {
				try {
					int count = countMatches(document, ref);
					record.setMatchCount(count);
					String status = SelectorHealthEvaluator.classify(count, baseline, dropRatio, minBaseline);
					record.setStatus(status);
					record.setMessage(messageFor(status, ref, count, baseline));
				} catch (Exception e) {
					record.setStatus(SelectorHealthRecord.STATUS_ERROR);
					record.setMessage(StringUtils.abbreviate(
							"选择器解析失败（语法可能已不兼容）: " + e.getMessage(), 1024));
				}
			}
			if (SelectorHealthEvaluator.isAnomaly(record.getStatus())) {
				record.setAlertRecordId(raiseAlert(flow, record));
			}
			records.add(healthRepository.save(record));
		}
		return records;
	}

	private String messageFor(String status, SelectorRef ref, int count, Integer baseline) {
		return switch (status) {
			case SelectorHealthRecord.STATUS_ZERO -> "选择器 [" + ref.selector + "] 0 匹配"
					+ (baseline == null ? "（无历史基线）" : "（基线 " + baseline + "）")
					+ "，页面结构可能已变更或登录态失效，请人工确认";
			case SelectorHealthRecord.STATUS_DROP -> "选择器 [" + ref.selector + "] 匹配数骤降："
					+ count + "（基线 " + baseline + "，跌幅阈值 "
					+ Math.round(SelectorHealthEvaluator.clampRatio(dropRatio) * 100) + "%），请人工确认";
			default -> "选择器 [" + ref.selector + "] 匹配 " + count + " 个"
					+ (baseline == null ? "（首次检查，建立基线）" : "（基线 " + baseline + "）");
		};
	}

	/** 异常落告警中心记录待人工确认；冷却期内同选择器已有未确认告警则复用，不重复生成 */
	private String raiseAlert(GitleeFlow flow, SelectorHealthRecord record) {
		try {
			long cooldownMs = Math.max(0, cooldownMinutes) * 60_000L;
			if (cooldownMs > 0) {
				List<SelectorHealthRecord> recent = healthRepository
						.findByFlowIdAndSelectorAndStatusInOrderByCreateDateDesc(flow.getId(),
								record.getSelector(),
								List.of(SelectorHealthRecord.STATUS_ZERO,
										SelectorHealthRecord.STATUS_DROP,
										SelectorHealthRecord.STATUS_ERROR),
								PageRequest.of(0, 1));
				if (!recent.isEmpty()) {
					SelectorHealthRecord last = recent.get(0);
					if (last.getAlertRecordId() != null && last.getCreateDate() != null
							&& System.currentTimeMillis() - last.getCreateDate().getTime() < cooldownMs
							&& alertRepository.findById(last.getAlertRecordId())
									.map(a -> AlertRecord.STATUS_OPEN.equals(a.getStatus()))
									.orElse(false)) {
						return last.getAlertRecordId();
					}
				}
			}
			AlertRecord alert = new AlertRecord();
			alert.setId(UUID.randomUUID().toString().replace("-", ""));
			alert.setRuleId(ALERT_RULE_ID);
			alert.setRuleName(ALERT_RULE_NAME);
			alert.setFlowId(flow.getId());
			alert.setFlowName(StringUtils.abbreviate(flow.getName(), 128));
			alert.setLevel(SelectorHealthEvaluator.alertLevel(record.getStatus()));
			alert.setMessage(StringUtils.abbreviate(
					"流程[" + flow.getName() + "] " + record.getMessage()
							+ "（健康检查不自动改流程，确认后请到编辑器修复选择器）", 1024));
			alert.setStatus(AlertRecord.STATUS_OPEN);
			alert.setNotified("0");
			alert.setCreateDate(new Date());
			alertRepository.save(alert);
			log.warn("选择器健康告警 flow={} selector={} status={}",
					flow.getName(), record.getSelector(), record.getStatus());
			return alert.getId();
		} catch (Exception e) {
			log.warn("选择器健康告警生成失败（检查记录仍落库）: {}", e.getMessage());
			return null;
		}
	}

	private Document fetch(FlowSelectors parsed) throws Exception {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(Math.max(1000, timeoutMs)))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(parsed.target.url))
				.timeout(Duration.ofMillis(Math.max(1000, timeoutMs)))
				.header("User-Agent", "Mozilla/5.0 (compatible; gitlee-flow selector-health)")
				.GET();
		Map<String, String> headers = new LinkedHashMap<>(parsed.target.headers);
		if (parsed.target.credentialRef != null) {
			if (credentialService == null) {
				throw new IllegalStateException("凭据库服务不可用，无法解析 credential="
						+ parsed.target.credentialRef);
			}
			// 登录态凭据请求头覆盖节点同名头；凭据过期/禁用在此抛错 -> ERROR 告警提示更新登录态
			headers.putAll(credentialService.resolveHeaders(parsed.target.credentialRef));
		}
		headers.forEach((name, value) -> {
			if (!RESTRICTED_HEADERS.contains(name.toLowerCase())) {
				try {
					builder.header(name, value); // 含登录态 Cookie，仅本次抓取使用
				} catch (IllegalArgumentException ignored) {
					// 非法请求头跳过，不阻断检查
				}
			}
		});
		HttpResponse<String> response = client.send(builder.build(),
				HttpResponse.BodyHandlers.ofString());
		int code = response.statusCode();
		if (code < 200 || code >= 400) {
			String hint = (code == 401 || code == 403) ? "（可能登录态失效或被反爬拦截）" : "";
			throw new IllegalStateException("HTTP " + code + hint);
		}
		return Jsoup.parse(response.body(), parsed.target.url);
	}

	private int countMatches(Document document, SelectorRef ref) {
		if (SelectorHealthEvaluator.TYPE_XPATH.equals(ref.type)) {
			return document.selectXpath(ref.selector).size();
		}
		return document.select(ref.selector).size();
	}

	// ---------- 查询 ----------

	public Page<SelectorHealthRecord> history(String flowId, String status, int page, int size) {
		return healthRepository.search(StringUtils.trimToNull(flowId),
				StringUtils.trimToNull(status),
				PageRequest.of(Math.max(0, page - 1), Math.min(200, Math.max(1, size))));
	}

	/** 流程概览：每流程选择器数、目标 URL、最近检查状态/时间 */
	public List<Map<String, Object>> flowOverview() {
		List<Map<String, Object>> result = new ArrayList<>();
		for (GitleeFlow flow : flowRepository.findAll()) {
			FlowSelectors parsed = SelectorHealthEvaluator.parseFlow(flow.getXml());
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("flowId", flow.getId());
			row.put("flowName", flow.getName());
			row.put("enabled", flow.getEnabled());
			row.put("selectorCount", parsed.selectors.size());
			row.put("url", parsed.target == null ? null : parsed.target.url);
			List<SelectorHealthRecord> latest = healthRepository
					.findByFlowIdOrderByCreateDateDesc(flow.getId(), PageRequest.of(0, 1));
			row.put("lastStatus", latest.isEmpty() ? null : latest.get(0).getStatus());
			row.put("lastCheckTime", latest.isEmpty() ? null : latest.get(0).getCreateDate());
			result.add(row);
		}
		return result;
	}

	/** {todayChecks, todayAnomalies, openAlerts, scheduledEnabled, intervalMinutes, dropRatio, cooldownMinutes} */
	public Map<String, Object> summary() {
		ZoneId zone = ZoneId.systemDefault();
		Date todayStart = Date.from(LocalDate.now(zone).atStartOfDay(zone).toInstant());
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("todayChecks", healthRepository.countByCreateDateGreaterThanEqual(todayStart));
		long anomalies = 0;
		for (String status : List.of(SelectorHealthRecord.STATUS_ZERO,
				SelectorHealthRecord.STATUS_DROP, SelectorHealthRecord.STATUS_ERROR)) {
			anomalies += healthRepository.countByStatusAndCreateDateGreaterThanEqual(status, todayStart);
		}
		result.put("todayAnomalies", anomalies);
		result.put("openAlerts", alertRepository.countByStatus(AlertRecord.STATUS_OPEN));
		result.put("scheduledEnabled", scheduledEnabled);
		result.put("intervalMinutes", intervalMinutes);
		result.put("dropRatio", dropRatio);
		result.put("cooldownMinutes", cooldownMinutes);
		return result;
	}

	private static void sleepQuietly(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}

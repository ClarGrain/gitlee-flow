package org.gitlee.flow.core.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.model.GitleeOutput;
import org.gitlee.flow.core.repository.ExecutionRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 执行历史落库与统计。落库失败只告警、绝不影响流程本身的执行结果。
 */
@Service
public class ExecutionRecordService {

	private static final Logger log = LoggerFactory.getLogger(ExecutionRecordService.class);

	private static final int MAX_ERROR_LENGTH = 8000;

	private final ExecutionRecordRepository repository;

	@Autowired(required = false)
	private DataQualityService dataQualityService;

	@Autowired(required = false)
	private org.gitlee.flow.core.repository.ExecutionCheckpointRepository checkpointRepository;

	@Value("${gitlee.execution.record-enabled:true}")
	private boolean recordEnabled;

	/** 编辑器测试运行是否也落库（triggerType=TEST），默认记录，可关 */
	@Value("${gitlee.execution.record-test:true}")
	private boolean recordTest;

	public ExecutionRecordService(ExecutionRecordRepository repository) {
		this.repository = repository;
	}

	/** 开始执行时写一行 RUNNING，返回记录 id（未启用/失败时返回 null）。 */
	@Transactional
	public String start(String flowId, String flowName, String triggerType) {
		if (!recordEnabled) {
			return null;
		}
		if (ExecutionRecord.TRIGGER_TEST.equals(triggerType) && !recordTest) {
			return null;
		}
		try {
			ExecutionRecord record = new ExecutionRecord();
			record.setId(UUID.randomUUID().toString().replace("-", ""));
			record.setFlowId(flowId);
			record.setFlowName(StringUtils.abbreviate(flowName, 128));
			record.setTriggerType(triggerType);
			record.setStatus(ExecutionRecord.STATUS_RUNNING);
			Date now = new Date();
			record.setStartTime(now);
			record.setCreateDate(now);
			repository.save(record);
			return record.getId();
		} catch (Exception e) {
			log.warn("执行历史落库(start)失败，不影响流程执行: {}", e.getMessage());
			return null;
		}
	}

	/** 执行结束回填状态/耗时/输出行数/错误信息。 */
	@Transactional
	public void finish(String recordId, boolean success, int outputCount, String errorMessage) {
		finish(recordId, success, outputCount, errorMessage, null);
	}

	/**
	 * 同上，并根据本次 outputs 计算数据质量报告落 quality_json
	 * （outputs 为 null 时不写质量报告；为空列表时 rowCount=0）。
	 * 质量计算失败只告警，不影响执行历史与流程结果。
	 */
	@Transactional
	public void finish(String recordId, boolean success, int outputCount, String errorMessage,
			List<GitleeOutput> outputs) {
		finish(recordId, success, outputCount, errorMessage, outputs, null, null);
	}

	/** 同上，并落失败归因分类与失败页面快照 */
	@Transactional
	public void finish(String recordId, boolean success, int outputCount, String errorMessage,
			List<GitleeOutput> outputs, String failureCategory, String snapshotHtml) {
		finish(recordId, success ? ExecutionRecord.STATUS_SUCCESS : ExecutionRecord.STATUS_FAILED,
				outputCount, errorMessage, outputs, failureCategory, snapshotHtml);
	}

	/** 状态机版 finish：SUCCESS / PARTIALLY_SUCCEEDED / FAILED */
	@Transactional
	public void finish(String recordId, String status, int outputCount, String errorMessage,
			List<GitleeOutput> outputs, String failureCategory, String snapshotHtml) {
		finish(recordId, status, outputCount, errorMessage, outputs, failureCategory, snapshotHtml, null);
	}

	@Transactional
	public void finish(String recordId, String status, int outputCount, String errorMessage,
			List<GitleeOutput> outputs, String failureCategory, String snapshotHtml, String nodeTimingsJson) {
		boolean success = ExecutionRecord.STATUS_SUCCESS.equals(status);
		if (recordId == null) {
			return;
		}
		try {
			repository.findById(recordId).ifPresent(record -> {
				Date now = new Date();
				record.setEndTime(now);
				if (record.getStartTime() != null) {
					record.setDurationMs(Math.max(0, now.getTime() - record.getStartTime().getTime()));
				}
				record.setStatus(status);
				record.setOutputCount(outputCount);
				record.setErrorMessage(errorMessage == null ? null
						: StringUtils.abbreviate(errorMessage, MAX_ERROR_LENGTH));
				record.setFailureCategory(success ? null : failureCategory);
				record.setSnapshotHtml(success ? null : snapshotHtml);
				record.setNodeTimingsJson(nodeTimingsJson);
				if (outputs != null) {
					try {
						DataQualityService quality = dataQualityService == null
								? new DataQualityService() : dataQualityService;
						record.setQualityJson(quality.analyzeToJson(outputs));
					} catch (Exception e) {
						log.warn("数据质量计算失败，不影响流程执行: {}", e.getMessage());
					}
				}
				repository.save(record);
			});
		} catch (Exception e) {
			log.warn("执行历史落库(finish)失败，不影响流程执行: {}", e.getMessage());
		}
	}

	public Page<ExecutionRecord> list(String flowId, String status, String triggerType, Integer days,
			int page, int size) {
		Page<ExecutionRecord> result = repository.search(blankToNull(flowId), blankToNull(status),
				blankToNull(triggerType), fromDays(days),
				PageRequest.of(Math.max(0, page - 1), clampSize(size)));
		markCheckpoints(result.getContent());
		return result;
	}

	/** 给记录打 hasCheckpoint 标（有 READY checkpoint 才显示续跑入口） */
	public void markCheckpoints(List<ExecutionRecord> records) {
		if (checkpointRepository == null || records == null || records.isEmpty()) {
			return;
		}
		try {
			List<String> ids = new ArrayList<>();
			for (ExecutionRecord record : records) {
				if (record.getId() != null) ids.add(record.getId());
			}
			if (ids.isEmpty()) return;
			java.util.Set<String> ready = new java.util.HashSet<>(checkpointRepository.findReadyExecutionIds(ids));
			for (ExecutionRecord record : records) {
				record.setHasCheckpoint(ready.contains(record.getId()));
			}
		} catch (Exception e) {
			// 打标失败不影响列表
		}
	}

	public Page<ExecutionRecord> failures(String flowId, Integer days, int page, int size) {
		return list(flowId, ExecutionRecord.STATUS_FAILED, null, days, page, size);
	}

	public ExecutionRecord get(String id) {
		return repository.findById(id).orElse(null);
	}

	/**
	 * 成功率统计。flowId 为空时统计全部并附带 byFlow 分流程明细；
	 * days 为空/<=0 表示不限时间。successRate 为 0~1 小数（无已完成记录时为 null）。
	 */
	public Map<String, Object> stats(String flowId, Integer days) {
		Date from = fromDays(days);
		String fid = blankToNull(flowId);
		long total = 0, success = 0, failed = 0, running = 0, partial = 0, outputTotal = 0;
		double durationWeighted = 0;
		long durationCount = 0;
		for (Object[] row : repository.statsByStatus(fid, from)) {
			String status = (String) row[0];
			long count = ((Number) row[1]).longValue();
			total += count;
			if (ExecutionRecord.STATUS_SUCCESS.equals(status)) {
				success = count;
			} else if (ExecutionRecord.STATUS_FAILED.equals(status)) {
				failed = count;
			} else if (ExecutionRecord.STATUS_RUNNING.equals(status)) {
				running = count;
			} else if (ExecutionRecord.STATUS_PARTIALLY_SUCCEEDED.equals(status)) {
				partial = count;
			}
			if (row[2] != null) {
				durationWeighted += ((Number) row[2]).doubleValue() * count;
				durationCount += count;
			}
			if (row[3] != null) {
				outputTotal += ((Number) row[3]).longValue();
			}
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("flowId", fid);
		result.put("days", days);
		result.put("total", total);
		result.put("success", success);
		result.put("failed", failed);
		result.put("running", running);
		result.put("partiallySucceeded", partial);
		long finished = success + failed + partial;
		result.put("successRate", finished == 0 ? null : round4((double) success / finished));
		result.put("avgDurationMs", durationCount == 0 ? null : Math.round(durationWeighted / durationCount));
		result.put("outputTotal", outputTotal);
		result.put("lastStartTime", repository.lastStartTime(fid));
		List<Map<String, Object>> byCategory = new ArrayList<>();
		for (Object[] row : repository.statsByFailureCategory(fid, from)) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("category", row[0]);
			item.put("label", FailureClassifier.label((String) row[0]));
			item.put("count", row[1] == null ? 0 : ((Number) row[1]).longValue());
			byCategory.add(item);
		}
		result.put("byFailureCategory", byCategory);
		if (fid == null) {
			List<Map<String, Object>> byFlow = new ArrayList<>();
			for (Object[] row : repository.statsByFlow(from)) {
				Map<String, Object> item = new LinkedHashMap<>();
				long flowTotal = ((Number) row[2]).longValue();
				long flowSuccess = row[3] == null ? 0 : ((Number) row[3]).longValue();
				long flowFailed = row[4] == null ? 0 : ((Number) row[4]).longValue();
				item.put("flowId", row[0]);
				item.put("flowName", row[1]);
				item.put("total", flowTotal);
				item.put("success", flowSuccess);
				item.put("failed", flowFailed);
				long flowFinished = flowSuccess + flowFailed;
				item.put("successRate", flowFinished == 0 ? null : round4((double) flowSuccess / flowFinished));
				item.put("avgDurationMs", row[5] == null ? null : Math.round(((Number) row[5]).doubleValue()));
				item.put("lastStartTime", row[6]);
				item.put("outputTotal", row[7] == null ? 0 : ((Number) row[7]).longValue());
				byFlow.add(item);
			}
			result.put("byFlow", byFlow);
		}
		return result;
	}

	/**
	 * 仪表盘执行统计：今日执行数/成功数/失败数/成功率、近7天每日执行数与成功数、
	 * 最近10条执行记录、失败TOP5流程。日期按服务器时区自然日划分；
	 * successRate 为 0~1 小数（今日无已完成记录时为 null）。
	 */
	public Map<String, Object> dashboardStats() {
		ZoneId zone = ZoneId.systemDefault();
		LocalDate today = LocalDate.now(zone);
		Date todayStart = Date.from(today.atStartOfDay(zone).toInstant());
		Date tomorrowStart = Date.from(today.plusDays(1).atStartOfDay(zone).toInstant());
		long todayTotal = repository.countByStartTimeGreaterThanEqualAndStartTimeLessThan(todayStart, tomorrowStart);
		long todaySuccess = repository.countByStartTimeGreaterThanEqualAndStartTimeLessThanAndStatus(
				todayStart, tomorrowStart, ExecutionRecord.STATUS_SUCCESS);
		long todayFailed = repository.countByStartTimeGreaterThanEqualAndStartTimeLessThanAndStatus(
				todayStart, tomorrowStart, ExecutionRecord.STATUS_FAILED);

		// 近7天（含今日）按日聚合，零填充
		LocalDate firstDay = today.minusDays(6);
		Date from = Date.from(firstDay.atStartOfDay(zone).toInstant());
		Map<LocalDate, long[]> byDay = new LinkedHashMap<>();
		for (int i = 0; i < 7; i++) {
			byDay.put(firstDay.plusDays(i), new long[3]); // [total, success, failed]
		}
		for (ExecutionRecord record : repository.findByStartTimeGreaterThanEqualOrderByStartTimeAsc(from)) {
			if (record.getStartTime() == null) {
				continue;
			}
			LocalDate day = record.getStartTime().toInstant().atZone(zone).toLocalDate();
			long[] counts = byDay.get(day);
			if (counts == null) {
				continue;
			}
			counts[0]++;
			if (ExecutionRecord.STATUS_SUCCESS.equals(record.getStatus())) {
				counts[1]++;
			} else if (ExecutionRecord.STATUS_FAILED.equals(record.getStatus())) {
				counts[2]++;
			}
		}
		List<Map<String, Object>> last7Days = new ArrayList<>();
		byDay.forEach((day, counts) -> {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("date", day.toString());
			item.put("total", counts[0]);
			item.put("success", counts[1]);
			item.put("failed", counts[2]);
			last7Days.add(item);
		});

		List<Map<String, Object>> failureTop = new ArrayList<>();
		for (Object[] row : repository.failureTopFlows(PageRequest.of(0, 5))) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("flowId", row[0]);
			item.put("flowName", row[1]);
			item.put("failedCount", row[2] == null ? 0 : ((Number) row[2]).longValue());
			failureTop.add(item);
		}

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("todayTotal", todayTotal);
		result.put("todaySuccess", todaySuccess);
		result.put("todayFailed", todayFailed);
		long todayFinished = todaySuccess + todayFailed;
		result.put("todaySuccessRate", todayFinished == 0 ? null : round4((double) todaySuccess / todayFinished));
		result.put("last7Days", last7Days);
		result.put("recentExecutions", repository.findTop10ByOrderByStartTimeDesc());
		result.put("failureTopFlows", failureTop);
		return result;
	}

	private static Date fromDays(Integer days) {
		if (days == null || days <= 0) {
			return null;
		}
		Calendar calendar = Calendar.getInstance();
		calendar.add(Calendar.DAY_OF_YEAR, -days);
		return calendar.getTime();
	}

	private static String blankToNull(String value) {
		return StringUtils.isBlank(value) ? null : value.trim();
	}

	private static int clampSize(int size) {
		return Math.min(200, Math.max(1, size));
	}

	private static double round4(double value) {
		return Math.round(value * 10000) / 10000.0;
	}
}

package org.gitlee.flow.core.service;

import java.util.Date;
import java.util.List;

import org.gitlee.flow.core.model.AlertRecord;
import org.gitlee.flow.core.model.ExecutionRecord;

/**
 * 告警判定纯逻辑（无 DB/网络依赖，可独立测试）。
 */
public final class AlertEvaluator {

	private AlertEvaluator() {
	}

	/** 失败率%（finished=0 时为 0） */
	public static double failureRatePercent(long finished, long failed) {
		if (finished <= 0) {
			return 0;
		}
		return failed * 100.0 / finished;
	}

	/**
	 * FAILURE_RATE 判定：窗口内已完成（SUCCESS+FAILED）>= minSamples 且失败率% >= threshold。
	 * minSamples<=0 按 1 处理；threshold 为 null 不触发。
	 */
	public static boolean shouldTriggerFailureRate(long finished, long failed, Double threshold,
			Integer minSamples) {
		if (threshold == null) {
			return false;
		}
		int min = minSamples == null || minSamples <= 0 ? 1 : minSamples;
		if (finished < min) {
			return false;
		}
		return failureRatePercent(finished, failed) >= threshold;
	}

	/** 最近状态列表（新->旧）开头的连续 FAILED 数，遇到非 FAILED 即停 */
	public static int consecutiveFailures(List<String> recentStatusesNewestFirst) {
		if (recentStatusesNewestFirst == null) {
			return 0;
		}
		int count = 0;
		for (String status : recentStatusesNewestFirst) {
			if (ExecutionRecord.STATUS_FAILED.equals(status)) {
				count++;
			} else {
				break;
			}
		}
		return count;
	}

	/** CONSECUTIVE_FAILURES 判定：连续失败数 >= threshold（threshold 为 null/<=0 不触发） */
	public static boolean shouldTriggerConsecutive(int consecutive, Double threshold) {
		if (threshold == null || threshold <= 0) {
			return false;
		}
		return consecutive >= threshold;
	}

	/** 是否在冷却期内：最近一条同规则同流程告警距今 < cooldownMinutes（cooldown<=0 表示无冷却） */
	public static boolean inCooldown(Date lastCreateDate, Date now, Integer cooldownMinutes) {
		if (lastCreateDate == null || now == null || cooldownMinutes == null || cooldownMinutes <= 0) {
			return false;
		}
		return now.getTime() - lastCreateDate.getTime() < cooldownMinutes.longValue() * 60_000L;
	}

	/** 失败率级别：>=80% 为 CRITICAL，否则 WARN */
	public static String levelForFailureRate(double ratePercent) {
		return ratePercent >= 80 ? AlertRecord.LEVEL_CRITICAL : AlertRecord.LEVEL_WARN;
	}

	/** 连续失败级别：>= 阈值 2 倍为 CRITICAL，否则 WARN */
	public static String levelForConsecutive(int consecutive, Double threshold) {
		if (threshold != null && threshold > 0 && consecutive >= threshold * 2) {
			return AlertRecord.LEVEL_CRITICAL;
		}
		return AlertRecord.LEVEL_WARN;
	}
}

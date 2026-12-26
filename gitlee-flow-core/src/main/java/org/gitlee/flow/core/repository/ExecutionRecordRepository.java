package org.gitlee.flow.core.repository;

import java.util.Date;
import java.util.List;

import org.gitlee.flow.core.model.ExecutionRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionRecordRepository extends JpaRepository<ExecutionRecord, String> {

	@Query("select r from ExecutionRecord r where (:flowId is null or r.flowId = :flowId) "
			+ "and (:status is null or r.status = :status) "
			+ "and (:triggerType is null or r.triggerType = :triggerType) "
			+ "and (:from is null or r.startTime >= :from) order by r.startTime desc")
	Page<ExecutionRecord> search(@Param("flowId") String flowId, @Param("status") String status,
			@Param("triggerType") String triggerType, @Param("from") Date from, Pageable pageable);

	/** [status, count, avgDurationMs, sumOutputCount] */
	@Query("select r.status, count(r), avg(r.durationMs), sum(r.outputCount) from ExecutionRecord r "
			+ "where (:flowId is null or r.flowId = :flowId) and (:from is null or r.startTime >= :from) group by r.status")
	List<Object[]> statsByStatus(@Param("flowId") String flowId, @Param("from") Date from);

	/** [flowId, flowName, total, successCount, failedCount, avgDurationMs, lastStartTime, sumOutputCount] */
	@Query("select r.flowId, max(r.flowName), count(r), "
			+ "sum(case when r.status = 'SUCCESS' then 1 else 0 end), "
			+ "sum(case when r.status = 'FAILED' then 1 else 0 end), "
			+ "avg(r.durationMs), max(r.startTime), sum(r.outputCount) "
			+ "from ExecutionRecord r where (:from is null or r.startTime >= :from) "
			+ "group by r.flowId order by count(r) desc")
	List<Object[]> statsByFlow(@Param("from") Date from);

	@Query("select max(r.startTime) from ExecutionRecord r where (:flowId is null or r.flowId = :flowId)")
	Date lastStartTime(@Param("flowId") String flowId);

	/** 时间区间内执行数（仪表盘今日统计） */
	long countByStartTimeGreaterThanEqualAndStartTimeLessThan(Date from, Date to);

	/** 时间区间内指定状态执行数 */
	long countByStartTimeGreaterThanEqualAndStartTimeLessThanAndStatus(Date from, Date to, String status);

	/** 最近 N 条执行记录 */
	List<ExecutionRecord> findTop10ByOrderByStartTimeDesc();

	/** 某时间点之后的全部记录（仪表盘近7天按日聚合，Java 侧分组） */
	List<ExecutionRecord> findByStartTimeGreaterThanEqualOrderByStartTimeAsc(Date from);

	/** [flowId, flowName, failedCount] 失败次数 TOP（用 Pageable 限条数） */
	@Query("select r.flowId, max(r.flowName), count(r) from ExecutionRecord r "
			+ "where r.status = 'FAILED' group by r.flowId order by count(r) desc")
	List<Object[]> failureTopFlows(Pageable pageable);

	/** 失败归因聚合 [failureCategory, count] */
	@Query("select r.failureCategory, count(r) from ExecutionRecord r "
			+ "where r.failureCategory is not null and (:flowId is null or r.flowId = :flowId) "
			+ "and (:from is null or r.startTime >= :from) group by r.failureCategory order by count(r) desc")
	List<Object[]> statsByFailureCategory(@Param("flowId") String flowId, @Param("from") Date from);

	/** 告警 FAILURE_RATE：窗口内已完成统计 [finished, failed]；flowId 为 null 时统计全部流程 */
	@Query("select count(r), sum(case when r.status = 'FAILED' then 1 else 0 end) "
			+ "from ExecutionRecord r where r.status in ('SUCCESS', 'FAILED') "
			+ "and (:flowId is null or r.flowId = :flowId) and r.startTime >= :from")
	List<Object[]> finishedStats(@Param("flowId") String flowId, @Param("from") Date from);

	/** 告警 CONSECUTIVE_FAILURES：某流程最近已完成状态（新->旧，用 Pageable 限条数） */
	@Query("select r.status from ExecutionRecord r where r.flowId = :flowId "
			+ "and r.status in ('SUCCESS', 'FAILED') order by r.startTime desc, r.endTime desc")
	List<String> recentStatuses(@Param("flowId") String flowId, Pageable pageable);
}

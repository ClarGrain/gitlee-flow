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
}

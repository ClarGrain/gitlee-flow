package org.gitlee.flow.core.repository;

import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.gitlee.flow.core.model.AlertRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AlertRecordRepository extends JpaRepository<AlertRecord, String> {

	@Query("select r from AlertRecord r where (:status is null or r.status = :status) "
			+ "order by r.createDate desc")
	Page<AlertRecord> search(@Param("status") String status, Pageable pageable);

	long countByStatus(String status);

	long countByCreateDateGreaterThanEqual(Date from);

	List<AlertRecord> findTop5ByOrderByCreateDateDesc();

	/** 冷却判断：同规则同流程最近一条告警（flowId 为 null 时匹配 flow_id is null） */
	@Query("select r from AlertRecord r where r.ruleId = :ruleId "
			+ "and ((:flowId is null and r.flowId is null) or r.flowId = :flowId) "
			+ "order by r.createDate desc")
	List<AlertRecord> findLatestByRuleAndFlow(@Param("ruleId") String ruleId,
			@Param("flowId") String flowId, Pageable pageable);

	default Optional<AlertRecord> findLatest(String ruleId, String flowId) {
		List<AlertRecord> list = findLatestByRuleAndFlow(ruleId, flowId,
				org.springframework.data.domain.PageRequest.of(0, 1));
		return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
	}
}

package org.gitlee.flow.core.repository;

import org.gitlee.flow.core.model.ExecutionOutput;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionOutputRepository extends JpaRepository<ExecutionOutput, String> {

	/** 按执行记录和/或流程查询输出行（至少给一个条件由调用方保证），按落库顺序 */
	@Query("select o from ExecutionOutput o where (:executionId is null or o.executionId = :executionId) "
			+ "and (:flowId is null or o.flowId = :flowId) order by o.createDate asc, o.rowIndex asc")
	Page<ExecutionOutput> search(@Param("executionId") String executionId, @Param("flowId") String flowId,
			Pageable pageable);

	long countByExecutionId(String executionId);

	/** 增量水位：createDate >= since（水位时间戳毫秒由调用方转 Date） */
	@Query("select o from ExecutionOutput o where (:executionId is null or o.executionId = :executionId) "
			+ "and (:flowId is null or o.flowId = :flowId) and (:since is null or o.createDate >= :since) "
			+ "order by o.createDate asc, o.rowIndex asc")
	Page<ExecutionOutput> searchSince(@Param("executionId") String executionId, @Param("flowId") String flowId,
			@Param("since") java.util.Date since, Pageable pageable);

	void deleteByExecutionId(String executionId);
}

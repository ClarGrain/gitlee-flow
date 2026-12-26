package org.gitlee.flow.core.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionCheckpointRepository extends JpaRepository<ExecutionCheckpoint, String> {

	Optional<ExecutionCheckpoint> findFirstByExecutionIdOrderByCreateDateDesc(String executionId);

	/** 一批执行记录中哪些有可续跑 checkpoint（运行记录列表打标用） */
	@Query("select c.executionId from ExecutionCheckpoint c where c.executionId in :ids and c.status = 'READY'")
	List<String> findReadyExecutionIds(@Param("ids") Collection<String> ids);
}

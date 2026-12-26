package org.gitlee.flow.core.repository;

import java.util.Date;
import java.util.List;

import org.gitlee.flow.core.model.ExecutionOutput;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionOutputRepository extends JpaRepository<ExecutionOutput, String> {

	/**
	 * 按执行记录和/或流程查询输出行（至少给一个条件由调用方保证），按落库顺序。
	 * 排序键 (createDate, rowIndex, id)：id 为主键、全局唯一，作为最终 tiebreaker，
	 * 保证同一秒落库的多个执行（createDate、rowIndex 都相同）也有确定全序，
	 * 分页/导出不会因排序不稳定而重复或漏行。
	 */
	@Query("select o from ExecutionOutput o where (:executionId is null or o.executionId = :executionId) "
			+ "and (:flowId is null or o.flowId = :flowId) "
			+ "order by o.createDate asc, coalesce(o.rowIndex, 0) asc, o.id asc")
	Page<ExecutionOutput> search(@Param("executionId") String executionId, @Param("flowId") String flowId,
			Pageable pageable);

	long countByExecutionId(String executionId);

	/**
	 * 增量窗口查询：只返回 createDate 落在 [since, until) 内的行。
	 * until 是导出开始时刻冻结的快照上界（由调用方编码进游标、跨页不变），
	 * 导出期间并发写入的行 createDate >= until，不进本次结果、也不会被水位越过，
	 * 下一轮增量（since = until）必然能拉到。
	 * 游标为键集（keyset）定位：cursorDate/cursorRowIndex/cursorId 是上一页最后一行的
	 * 排序键三元组，只返回严格排在其后的行；排序含唯一 id，不重不漏。
	 * cursorDate 为 null 表示从窗口起点开始（此时其余游标参数忽略）。
	 */
	@Query("select o from ExecutionOutput o where (:executionId is null or o.executionId = :executionId) "
			+ "and (:flowId is null or o.flowId = :flowId) "
			+ "and (:since is null or o.createDate >= :since) and o.createDate < :until "
			+ "and (:cursorDate is null or o.createDate > :cursorDate "
			+ "or (o.createDate = :cursorDate and (coalesce(o.rowIndex, 0) > :cursorRowIndex "
			+ "or (coalesce(o.rowIndex, 0) = :cursorRowIndex and o.id > :cursorId)))) "
			+ "order by o.createDate asc, coalesce(o.rowIndex, 0) asc, o.id asc")
	List<ExecutionOutput> searchWindow(@Param("executionId") String executionId, @Param("flowId") String flowId,
			@Param("since") Date since, @Param("until") Date until,
			@Param("cursorDate") Date cursorDate, @Param("cursorRowIndex") int cursorRowIndex,
			@Param("cursorId") String cursorId, Pageable pageable);

	/** 增量窗口 [since, until) 内的总行数（与 searchWindow 同一窗口，供 total 字段）。 */
	@Query("select count(o) from ExecutionOutput o where (:executionId is null or o.executionId = :executionId) "
			+ "and (:flowId is null or o.flowId = :flowId) "
			+ "and (:since is null or o.createDate >= :since) and o.createDate < :until")
	long countWindow(@Param("executionId") String executionId, @Param("flowId") String flowId,
			@Param("since") Date since, @Param("until") Date until);

	/**
	 * 按执行记录 bulk 删除输出行（JPQL 直接执行 DELETE，不是派生删除的逐实体删除）。
	 * 派生删除走实体删除、Hibernate flush 顺序先 insert 后 delete，同 execution
	 * 重存时新行 idempotency_key 与待删旧行撞唯一索引且异常在事务提交时才抛。
	 * bulk delete 在调用时即落库删除，之后再 insert 同 key 不冲突；
	 * flushAutomatically 先刷待写实体、clearAutomatically 清除已删实体的托管状态。
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from ExecutionOutput o where o.executionId = :executionId")
	int deleteByExecutionId(@Param("executionId") String executionId);
}

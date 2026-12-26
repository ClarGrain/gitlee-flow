package org.gitlee.flow.core.repository;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExecutionCheckpointRepository extends JpaRepository<ExecutionCheckpoint, String> {

	Optional<ExecutionCheckpoint> findFirstByExecutionIdOrderByCreateDateDesc(String executionId);

	/** 一批执行记录中哪些有可续跑 checkpoint（运行记录列表打标用） */
	@Query("select c.executionId from ExecutionCheckpoint c where c.executionId in :ids and c.status = 'READY'")
	List<String> findReadyExecutionIds(@Param("ids") Collection<String> ids);

	/*
	 * 租约 fencing CAS：所有租约写操作都是单条 UPDATE ... WHERE 版本/持有者匹配，
	 * 靠数据库行锁串行化，不存在读-改-写竞态。leaseVersion 为 fencing token，
	 * 抢占/释放/消费时 +1，旧 token 随即失效（旧持有者续期/释放/写 checkpoint 均命中 0 行）。
	 * 存量行 lease_version 为 null 时按 0 处理。
	 */

	/** 抢占租约：版本须等于 expectedVersion（读到的版本），且无租约/已过期/同持有者重抢。成功后 token=expectedVersion+1 */
	@Modifying(clearAutomatically = true)
	@Query("update ExecutionCheckpoint c set c.leaseOwner = :owner, c.leaseUntil = :until, "
			+ "c.leaseVersion = coalesce(c.leaseVersion, 0) + 1, c.updateDate = :now "
			+ "where c.id = :id and c.status = 'READY' and coalesce(c.leaseVersion, 0) = :expectedVersion "
			+ "and (c.leaseUntil is null or c.leaseUntil <= :now or c.leaseOwner = :owner)")
	int casAcquireLease(@Param("id") String id, @Param("owner") String owner,
			@Param("expectedVersion") long expectedVersion,
			@Param("now") Date now, @Param("until") Date until);

	/** 续期：仅当前持有者带当前 token 可续（token 不变）；已被抢占则命中 0 行 */
	@Modifying(clearAutomatically = true)
	@Query("update ExecutionCheckpoint c set c.leaseUntil = :until, c.updateDate = :now "
			+ "where c.id = :id and c.status = 'READY' and c.leaseOwner = :owner and c.leaseVersion = :token")
	int casRenewLease(@Param("id") String id, @Param("owner") String owner,
			@Param("token") long token, @Param("now") Date now, @Param("until") Date until);

	/** 释放：仅当前持有者带当前 token 可释放；释放同时 +1 使该 token 立即失效 */
	@Modifying(clearAutomatically = true)
	@Query("update ExecutionCheckpoint c set c.leaseOwner = null, c.leaseUntil = null, "
			+ "c.leaseVersion = coalesce(c.leaseVersion, 0) + 1, c.updateDate = :now "
			+ "where c.id = :id and c.status = 'READY' and c.leaseOwner = :owner and c.leaseVersion = :token")
	int casReleaseLease(@Param("id") String id, @Param("owner") String owner,
			@Param("token") long token, @Param("now") Date now);

	/** 写 checkpoint（标记已续跑）：仅当前持有者带当前 token 可写，旧持有者命中 0 行 */
	@Modifying(clearAutomatically = true)
	@Query("update ExecutionCheckpoint c set c.status = 'CONSUMED', c.resumedExecutionId = :resumedExecutionId, "
			+ "c.leaseOwner = null, c.leaseUntil = null, "
			+ "c.leaseVersion = coalesce(c.leaseVersion, 0) + 1, c.updateDate = :now "
			+ "where c.id = :id and c.status = 'READY' and c.leaseOwner = :owner and c.leaseVersion = :token")
	int casMarkConsumed(@Param("id") String id, @Param("owner") String owner,
			@Param("token") long token, @Param("resumedExecutionId") String resumedExecutionId,
			@Param("now") Date now);
}

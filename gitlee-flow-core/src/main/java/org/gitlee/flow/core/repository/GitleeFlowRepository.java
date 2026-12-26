package org.gitlee.flow.core.repository;

import java.util.Date;
import java.util.List;

import org.gitlee.flow.core.model.GitleeFlow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * 爬虫资源库 实现爬虫的入库
 * @author Administrator
 *
 */
public interface GitleeFlowRepository extends JpaRepository<GitleeFlow, String>{

	@Modifying
	@Query(value = "insert into sp_flow(id,name,xml,enabled) values(?1,?2,?3,'0')",nativeQuery = true)
	public int insertGitleeFlow(String id,String name,String xml);
	
	@Modifying
	@Query(value = "update sp_flow set name = ?2,xml = ?3 where id = ?1",nativeQuery = true)
	public int updateGitleeFlow(String id,String name,String xml);
	
	@Modifying
	@Query(value = "update sp_flow set execute_count = 0 where id = ?1",nativeQuery = true)
	public int resetExecuteCount(String id);
	
	@Modifying
	@Query(value = "update sp_flow set execute_count = ifnull(execute_count,0) + 1,last_execute_time = ?2,next_execute_time = ?3 where id = ?1",nativeQuery = true)
	public int executeCountIncrementAndExecuteTime(String id,Date lastExecuteTime,Date nextExecuteTime);
	
	@Modifying
	@Query(value = "update sp_flow set execute_count = ifnull(execute_count,0) + 1,last_execute_time = ?2 where id = ?1",nativeQuery = true)
	public int executeCountIncrement(String id,Date lastExecuteTime);
	
	@Modifying
	@Query(value = "update sp_flow set cron = ?2,next_execute_time = ?3 where id = ?1",nativeQuery = true)
	public int resetCornExpression(String id,String cron,Date nextExecuteTime);
	
	@Modifying
	@Query(value = "update sp_flow set enabled = ?2 where id = ?1",nativeQuery = true)
	public int resetGitleeStatus(String id,String enabled);
	
	@Query(value = "select new GitleeFlow(id,name) from GitleeFlow")
	public List<GitleeFlow> selectFlows();
	
	@Query(value = "select new GitleeFlow(id,name) from GitleeFlow where id != ?1")
	public List<GitleeFlow> selectOtherFlows(String id);

	/** 按名称模糊搜索（不区分大小写） */
	public Page<GitleeFlow> findByNameContainingIgnoreCase(String keyword, Pageable pageable);

	/** 指定启用状态的流程数 */
	public long countByEnabled(String enabled);
}

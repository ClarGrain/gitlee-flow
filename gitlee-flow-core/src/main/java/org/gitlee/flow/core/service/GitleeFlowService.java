package org.gitlee.flow.core.service;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.annotation.PostConstruct;
import jakarta.transaction.Transactional;

import org.apache.commons.lang3.StringUtils;
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerUtils;
import org.quartz.spi.OperableTrigger;
import org.gitlee.flow.core.job.GitleeJobManager;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.repository.GitleeFlowRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Example;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/**
 * 爬虫流程执行服务
 * @author Administrator
 *
 */
@Service
public class GitleeFlowService {
	
	@Autowired
	private GitleeFlowRepository repository;
	
	@Autowired
	private GitleeJobManager gitleeJobManager;
	
	@Autowired(required = false)
	private FlowVersionService flowVersionService;

	@Autowired(required = false)
	private FlowTransferService flowTransferService;
	
	@PostConstruct
	private void initJobs(){
		GitleeFlow gitleeFlow = new GitleeFlow();
		gitleeFlow.setEnabled("1");
		List<GitleeFlow> gitleeFlows = repository.findAll(Example.of(gitleeFlow));
		if(gitleeFlows != null){
			for (GitleeFlow sf : gitleeFlows) {
				if(StringUtils.isNotEmpty(sf.getCron())){
					gitleeJobManager.addJob(sf);
				}
			}
		}
	}
	
	public Page<GitleeFlow> findAll(Pageable pageable){
		return repository.findAll(pageable);
	}

	/** 列表查询：keyword 非空时按名称模糊搜索 */
	public Page<GitleeFlow> findAll(Pageable pageable, String keyword){
		if(StringUtils.isBlank(keyword)){
			return repository.findAll(pageable);
		}
		return repository.findByNameContainingIgnoreCase(keyword.trim(), pageable);
	}

	public long countAll(){
		return repository.count();
	}

	public long countEnabled(){
		return repository.countByEnabled("1");
	}

	/** 参数校验：name 非空；cron 非空时必须是合法 Quartz 表达式 */
	public static void validate(String name, String cron){
		if(StringUtils.isBlank(name)){
			throw new IllegalArgumentException("流程名称不能为空");
		}
		validateCron(cron);
	}

	public static void validateCron(String cron){
		if(StringUtils.isNotBlank(cron) && !CronExpression.isValidExpression(cron.trim())){
			throw new IllegalArgumentException("cron表达式不合法: " + cron);
		}
	}

	private GitleeFlow requireFlow(String id){
		if(StringUtils.isBlank(id)){
			throw new IllegalArgumentException("流程id不能为空");
		}
		return repository.findById(id)
				.orElseThrow(() -> new IllegalArgumentException("流程不存在: " + id));
	}

	/** 复制流程：名称加「副本」，新 id，enabled=0（不自动调度），返回新流程 */
	@Transactional
	public GitleeFlow copy(String id){
		GitleeFlow source = requireFlow(id);
		GitleeFlow copy = new GitleeFlow();
		copy.setName(source.getName() + "副本");
		copy.setXml(source.getXml());
		copy.setCron(source.getCron());
		copy.setEnabled("0");
		copy.setCreateDate(new Date());
		copy.setExecuteCount(0);
		return repository.save(copy);
	}

	/** 导出流程 JSON（schemaVersion=2，只带 credentialRef，敏感明文清洗），可经 import 还原 */
	public Map<String, Object> exportFlow(String id){
		GitleeFlow flow = requireFlow(id);
		if(flowTransferService != null){
			return flowTransferService.exportData(flow.getName(), flow.getCron(), flow.getXml());
		}
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("schemaVersion", 2);
		data.put("name", flow.getName());
		data.put("cron", flow.getCron());
		data.put("xml", flow.getXml());
		return data;
	}

	/** 导入流程 JSON（name/cron/xml）创建新流程，enabled=0，返回新流程 */
	@Transactional
	public GitleeFlow importFlow(String name, String cron, String xml){
		validate(name, cron);
		GitleeFlow flow = new GitleeFlow();
		flow.setName(name.trim());
		flow.setCron(StringUtils.isBlank(cron) ? null : cron.trim());
		flow.setXml(xml);
		flow.setEnabled("0");
		flow.setCreateDate(new Date());
		flow.setExecuteCount(0);
		if(StringUtils.isNotEmpty(flow.getCron())){
			CronTrigger trigger = TriggerBuilder.newTrigger()
					.withIdentity("Caclulate Next Execute Date")
					.withSchedule(CronScheduleBuilder.cronSchedule(flow.getCron()))
					.build();
			flow.setNextExecuteTime(trigger.getStartTime());
		}
		return repository.save(flow);
	}
	
	@Transactional
	public int executeCountIncrement(String id, Date lastExecuteTime, Date nextExecuteTime){
		if(nextExecuteTime == null){
			return repository.executeCountIncrement(id, lastExecuteTime);
		}
		return repository.executeCountIncrementAndExecuteTime(id, lastExecuteTime, nextExecuteTime);
		
	}
	
	/**
	 * 重置定时任务
	 * @param id 爬虫的ID
	 * @param cron 定时器
	 */
	@Transactional
	public void resetCornExpression(String id, String cron){
		validateCron(cron);
		CronTrigger trigger = TriggerBuilder.newTrigger()
				.withIdentity("Caclulate Next Execute Date")
				.withSchedule(CronScheduleBuilder.cronSchedule(cron))
				.build();
		repository.resetCornExpression(id, cron, trigger.getStartTime());
		gitleeJobManager.remove(id);
		GitleeFlow gitleeFlow = get(id);
		if("1".equals(gitleeFlow.getEnabled()) && StringUtils.isNotEmpty(gitleeFlow.getCron())){
			gitleeJobManager.addJob(gitleeFlow);
		}
	}
	
	@Transactional
	public void save(GitleeFlow gitleeFlow){
		save(gitleeFlow, null, null);
	}
	/** 保存并自动留版（remark 变更说明、operator 操作人，可为空） */
	@Transactional
	public void save(GitleeFlow gitleeFlow, String remark, String operator){
		validate(gitleeFlow.getName(), gitleeFlow.getCron());
		if(StringUtils.isNotEmpty(gitleeFlow.getCron())){
			CronTrigger trigger = TriggerBuilder.newTrigger()
							.withIdentity("Caclulate Next Execute Date")
							.withSchedule(CronScheduleBuilder.cronSchedule(gitleeFlow.getCron()))
							.build();
			gitleeFlow.setNextExecuteTime(trigger.getStartTime());
		}
		if(StringUtils.isNotEmpty(gitleeFlow.getId())){	//修改
			repository.updateGitleeFlow(gitleeFlow.getId(), gitleeFlow.getName(), gitleeFlow.getXml());
			gitleeJobManager.remove(gitleeFlow.getId());
			gitleeFlow = get(gitleeFlow.getId());
			if("1".equals(gitleeFlow.getEnabled()) && StringUtils.isNotEmpty(gitleeFlow.getCron())){
				gitleeJobManager.addJob(gitleeFlow);
			}
			
		}else{
			String id = UUID.randomUUID().toString().replace("-", "");
			repository.insertGitleeFlow(id, gitleeFlow.getName(), gitleeFlow.getXml());
			gitleeFlow.setId(id);
		}
		if(flowVersionService != null && StringUtils.isNotEmpty(gitleeFlow.getId())){
			try{ flowVersionService.record(gitleeFlow.getId(), gitleeFlow.getName(), gitleeFlow.getXml(),
					gitleeFlow.getCron(), remark, operator); }catch(Exception ignored){}
		}
	}
	@Transactional
	public void stop(String id){
		repository.resetGitleeStatus(id,"0");
		gitleeJobManager.remove(id);
	}
	@Transactional
	public void start(String id){
		gitleeJobManager.remove(id);
		GitleeFlow gitleeFlow = get(id);
		gitleeJobManager.addJob(gitleeFlow);
		repository.resetGitleeStatus(id,"1");
	}
	@Transactional
	public void run(String id){
		gitleeJobManager.run(id);
	}
	
	@Transactional
	public void resetExecuteCount(String id){
		repository.resetExecuteCount(id);
	}
	public void remove(String id){
		repository.deleteById(id);
		gitleeJobManager.remove(id);
	}
	
	public GitleeFlow get(String id){
		return repository.getReferenceById(id);
	}
	
	public List<GitleeFlow> selectOtherFlows(String id){
		return repository.selectOtherFlows(id);
	}
	
	public List<GitleeFlow> selectFlows(){
		return repository.selectFlows();
	}

    /**
     * 根据表达式获取最近几次运行时间
	 * @param cron 表达式
	 * @param numTimes 几次
	 * @return
     */
	public List<String> getRecentTriggerTime(String cron,int numTimes) {
		List<String> list = new ArrayList<String>();
		CronTrigger trigger = null;
		try {
			trigger = TriggerBuilder.newTrigger()
					.withSchedule(CronScheduleBuilder.cronSchedule(cron))
					.build();
		}catch (Exception e) {
			list.add("cron表达式 "+cron+" 有误：" + e.getCause());
			return list;
		}
		List<Date> dates = TriggerUtils.computeFireTimes((OperableTrigger) trigger, null, numTimes);
		SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
		for (Date date : dates) {
			list.add(dateFormat.format(date));
		}
		return list;
	}

}

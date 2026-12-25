package org.gitlee.flow.core.job;

import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gitlee.flow.core.model.GitleeFlow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 爬虫定时执行管理
 * @author Administrator
 *
 */
@Component
public class GitleeJobManager {
	
	private static Logger logger = LoggerFactory.getLogger(GitleeJobManager.class);
	
	private final static String JOB_NAME = "GITLEE_TASK_";
	
	public final static String JOB_PARAM_NAME = "GITLEE_FLOW";
	
	@Autowired
	private GitleeJob spioderJob;
	
	/**
	 * 调度器
	 */
	@Autowired
	private Scheduler scheduler;
	
	private JobKey getJobKey(String id){
		return JobKey.jobKey(JOB_NAME + id);
	}
	
	/**
	 * 获取定时任务触发器Cron
	 * @param id CronTrigger的ID
	 * @return CronTrigger触发器
	 */
	public CronTrigger getCronTrigger(String id) {
        try {
            return (CronTrigger) scheduler.getTrigger(getTriggerKey(id));
        } catch (SchedulerException e) {
        	logger.error("获取CronTrigger出错",e);
            return null;
        }
    }

	private TriggerKey getTriggerKey(String id){
		return TriggerKey.triggerKey(JOB_NAME + id);
	}
	
	/**
	 * 新建定时任务
	 * @param gitleeFlow 爬虫流程图
	 * @return boolean true/false
	 */
	public boolean addJob(GitleeFlow gitleeFlow){
		try {
			JobDetail job = JobBuilder.newJob(GitleeJob.class).withIdentity(getJobKey(gitleeFlow.getId())).build();
			job.getJobDataMap().put(JOB_PARAM_NAME, gitleeFlow);
			
			CronScheduleBuilder cronScheduleBuilder = CronScheduleBuilder.cronSchedule(gitleeFlow.getCron()).withMisfireHandlingInstructionDoNothing();
			
			CronTrigger trigger = TriggerBuilder.newTrigger().withIdentity(getTriggerKey(gitleeFlow.getId())).withSchedule(cronScheduleBuilder).build();
			
			scheduler.scheduleJob(job,trigger);
			
			return true;
		} catch (SchedulerException e) {
			logger.error("创建定时任务出错",e);
			return false;
		}
	}
	
	public boolean updateJob(GitleeFlow gitleeFlow){
		try {
			if(getCronTrigger(gitleeFlow.getId()) != null){
				TriggerKey triggerKey = getTriggerKey(gitleeFlow.getId());
				CronScheduleBuilder cronScheduleBuilder = CronScheduleBuilder.cronSchedule(gitleeFlow.getCron())
			    		.withMisfireHandlingInstructionDoNothing();
				CronTrigger trigger = TriggerBuilder.newTrigger().withIdentity(getTriggerKey(gitleeFlow.getId())).withSchedule(cronScheduleBuilder).build();
				trigger.getJobDataMap().put(JOB_PARAM_NAME, gitleeFlow);
				scheduler.rescheduleJob(triggerKey, trigger);
			}
			return true;
		} catch (SchedulerException e) {
			logger.error("修改定时任务失败",e);
			return false;
		}
	}
	
	public void run(String id){
		new Thread(()->{
			spioderJob.run(id);
		}).start();
	}
	
	public boolean remove(String id){
		try {
			scheduler.deleteJob(getJobKey(id));
			return true;
		} catch (SchedulerException e) {
			logger.error("删除定时任务失败",e);
			return false;
		}
	}

}

package org.gitlee.flow.core.job;

import java.util.Date;

import org.apache.commons.lang3.time.DateFormatUtils;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.GitleeFlowService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.quartz.QuartzJobBean;
import org.springframework.stereotype.Component;

/**
 * 爬虫定时执行
 * @author Administrator
 *
 */
@Component
public class GitleeJob extends QuartzJobBean{
	
	private static Logger logger = LoggerFactory.getLogger(GitleeJob.class);
	
	private static org.springframework.beans.factory.ObjectProvider<Gitlee> gitleeProvider;
	
	private static org.springframework.beans.factory.ObjectProvider<GitleeFlowService> gitleeFlowServiceProvider;
	
	@Value("${gitlee.job.enable:true}")
	private boolean gitleeJobEnable;

	@Override
	protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
		if(!gitleeJobEnable){
			return;
		}
		JobDataMap dataMap = context.getMergedJobDataMap();
		GitleeFlow gitleeFlow = (GitleeFlow) dataMap.get(GitleeJobManager.JOB_PARAM_NAME);
		run(gitleeFlow,context.getNextFireTime(),ExecutionRecord.TRIGGER_SCHEDULED);
	}
	
	public void run(String id){
		run(gitleeFlowServiceProvider.getObject().get(id),null,ExecutionRecord.TRIGGER_MANUAL);
	}
	
	public void run(GitleeFlow gitleeFlow,Date nextExecuteTime,String triggerType){
		Date now = new Date();
		try {
			logger.info("开始执行任务{}",gitleeFlow.getName());
			gitleeProvider.getObject().run(gitleeFlow,new java.util.HashMap<>(),triggerType);
			logger.info("执行任务{}完毕，下次执行时间：{}",gitleeFlow.getName(),nextExecuteTime == null ? null: DateFormatUtils.format(nextExecuteTime, "yyyy-MM-dd HH:mm:ss"));
		} catch (Exception e) {
			logger.error("执行任务{}出错",gitleeFlow.getName(),e);
		}
		gitleeFlowServiceProvider.getObject().executeCountIncrement(gitleeFlow.getId(), now, nextExecuteTime);
	}

	@Autowired
	public void setGitlee(org.springframework.beans.factory.ObjectProvider<Gitlee> gitleeProvider) {
		GitleeJob.gitleeProvider = gitleeProvider;
	}

	@Autowired
	public void setGitleeFlowService(org.springframework.beans.factory.ObjectProvider<GitleeFlowService> gitleeFlowServiceProvider) {
		GitleeJob.gitleeFlowServiceProvider = gitleeFlowServiceProvider;
	}

}

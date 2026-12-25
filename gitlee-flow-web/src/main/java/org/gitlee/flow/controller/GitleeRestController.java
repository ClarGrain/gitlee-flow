package org.gitlee.flow.controller;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.GitleeFlowService;
import org.gitlee.flow.model.JsonBean;
import org.gitlee.flow.model.GitleeOutput;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/rest")
public class GitleeRestController {
	
	private static Logger logger = LoggerFactory.getLogger(GitleeRestController.class);
	
	@Autowired
	private GitleeFlowService gitleeFlowService;
	
	@Autowired
	private Gitlee gitlee;
	
	@RequestMapping("/run/{id}")
	public JsonBean<List<GitleeOutput>> run(@PathVariable("id")String id,@RequestBody(required = false)Map<String,Object> params){
		GitleeFlow flow = gitleeFlowService.get(id);
		if(flow == null){
			return new JsonBean<>(0, "找不到此爬虫信息");
		}
		List<GitleeOutput> outputs = null;
		try{
			outputs = gitlee.run(flow,params,ExecutionRecord.TRIGGER_REST);	
		}catch(Exception e){
			logger.error("执行爬虫失败",e);
			return new JsonBean<>(-1, "执行失败");
		}
		return new JsonBean<>(outputs);
	}
	
}

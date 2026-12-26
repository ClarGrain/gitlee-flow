package org.gitlee.flow.core.executor.shape;

import java.util.Map;

import jakarta.transaction.Transactional;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.GitleeFlowService;
import org.gitlee.flow.core.utils.GitleeFlowUtils;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 子流程执行器
 * @author Administrator
 *
 */
@Component
public class ProcessExecutor implements ShapeExecutor{
	
	public static final String FLOW_ID = "flowId";
	
	@Autowired
	private GitleeFlowService gitleeFlowService;
	
	@Autowired
	private org.springframework.beans.factory.ObjectProvider<Gitlee> gitleeProvider;
	
	@Override
	@Transactional
	public void execute(GitleeNode node, GitleeContext context, Map<String,Object> variables) {
		if (context.isDebugMode()) {
			// 调试隔离：子流程可包含写库/发送/导出等任意副作用，调试时只模拟不执行，
			// 也不借用正式 context 的线程池/输出/checkpoint 状态。
			variables.put("processResult", "[debug simulated: subflow not executed]");
			context.info("调试隔离：子流程未真实执行（模拟）flowId={}", node.getStringJsonValue("flowId"));
			return;
		}
		String flowId = node.getStringJsonValue("flowId");
		GitleeFlow gitleeFlow = gitleeFlowService.get(flowId);
		if(gitleeFlow != null){
			context.debug("执行子流程:{}", gitleeFlow.getName());
			GitleeNode root = GitleeFlowUtils.loadXMLFromString(gitleeFlow.getXml());
			gitleeProvider.getObject().executeNode(context.getThreadPool(),null,root,context,variables);
		}else{
			context.debug("执行子流程:{}", flowId);
		}
		
	}

	@Override
	public String supportShape() {
		return "process";
	}

}

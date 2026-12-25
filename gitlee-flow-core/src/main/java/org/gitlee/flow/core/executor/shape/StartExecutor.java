package org.gitlee.flow.core.executor.shape;

import java.util.Map;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.stereotype.Component;

/**
 * 开始执行器
 * @author Administrator
 *
 */
@Component
public class StartExecutor implements ShapeExecutor{

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String,Object> variables) {
		
	}

	@Override
	public String supportShape() {
		return "start";
	}

}

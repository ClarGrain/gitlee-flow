package org.gitlee.flow.listener;

import org.gitlee.flow.context.GitleeContext;

public interface GitleeListener {

	/**
	 * 开始执行之前
	 */
	public void beforeStart(GitleeContext context);
	
	/**
	 * 执行完毕之后
	 */
	public void afterEnd(GitleeContext context);
	
}

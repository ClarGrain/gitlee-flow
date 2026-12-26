package org.gitlee.flow.context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gitlee.flow.model.GitleeLog;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.GitleeOutput;
import org.gitlee.flow.utils.ThreadPool;

/**
 * 爬虫上下文集合
 * @author jmxd
 *
 */
public class GitleeContext extends HashMap<String, Object>{
	
	private static final Logger log = LoggerFactory.getLogger(GitleeContext.class);
	
	private String id = UUID.randomUUID().toString().replace("-", "");
	
	private static final long serialVersionUID = 8379177178417619790L;
	/**
	 * 爬虫输出参数列表
	 */
	private List<GitleeOutput> outputs = new ArrayList<>();
	
	private ThreadPool threadPool;
	
	private GitleeNode rootNode;
	
	private boolean running = true;

	/** 本次执行中节点级错误（线程安全），用于执行历史判定成败与记录错误信息 */
	private final List<String> errors = Collections.synchronizedList(new ArrayList<>());

	public void addError(String error){
		if(error != null && !error.isBlank()){
			this.errors.add(error);
		}
	}

	public List<String> getErrors(){
		synchronized(this.errors){
			return new ArrayList<>(this.errors);
		}
	}

	public boolean hasErrors(){
		return !this.errors.isEmpty();
	}
	
	public List<GitleeOutput> getOutputs() {
		return outputs;
	}
	
	
	public boolean isRunning() {
		return running;
	}

	public void setRunning(boolean running) {
		this.running = running;
	}

	public void setOutputs(List<GitleeOutput> outputs) {
		this.outputs = outputs;
	}
	
	public void addOutput(GitleeOutput output){
		this.outputs.add(output);
	}
	
	
	public ThreadPool getThreadPool() {
		return threadPool;
	}

	public void setThreadPool(ThreadPool threadPool) {
		this.threadPool = threadPool;
	}
	
	public GitleeNode getRootNode() {
		return rootNode;
	}

	public void setRootNode(GitleeNode rootNode) {
		this.rootNode = rootNode;
	}
	
	public String getId() {
		return id;
	}
	
	public void info(String message,Object ... variables){
		log("info",message,variables);
	}
	
	public void debug(String message,Object ... variables){
		log("debug",message,variables);
	}
	
	public void error(String message,Object ... variables){
		log("error",message,variables);
	}

	public void log(String level,String message,Object ... variables){
		if("info".equals(level)){
			log.info(message,variables);
		}else if("debug".equals(level) && log.isDebugEnabled()){
			log.debug(message,variables);
		}else if("error".equals(level)){
			log.error(message, variables);
		}
		this.log(new GitleeLog(level, message, variables));
	}
	
	public void log(GitleeLog log){
		
	}

	/**
	 * 节点实时进度事件（可重写，默认空实现）。
	 * type: nodeStart（executor 执行前）/ nodeEnd（执行成功后）/ nodeError（执行异常）；
	 * variables 为该节点当前变量（实现方如需外发应先做快照截断，见 VariableSnapshot）。
	 * 事件回调异常不应影响流程执行，调用方已兜底。
	 */
	public void nodeEvent(String type, GitleeNode node, Map<String, Object> variables){
	}
}

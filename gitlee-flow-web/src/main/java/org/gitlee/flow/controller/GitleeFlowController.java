package org.gitlee.flow.controller;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.annotation.Comment;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.FlowVersionService;
import org.gitlee.flow.core.service.GitleeFlowService;
import jakarta.servlet.http.HttpServletRequest;
import org.gitlee.flow.security.AuthInterceptor;
import org.gitlee.flow.executor.FunctionExecutor;
import org.gitlee.flow.executor.FunctionExtension;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.JsonBean;
import org.gitlee.flow.model.Shape;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 爬虫Controller
 * @author Administrator
 *
 */
@RestController
@RequestMapping("/gitlee")
public class GitleeFlowController {
	
	@Autowired
	private List<ShapeExecutor> executors;
	
	@Autowired
	private List<FunctionExecutor> functionExecutors;
	
	@Autowired
	private List<FunctionExtension> functionExtensions;
	
	@Autowired
	private List<Grammerable> grammerables;
	
	@Autowired
	private GitleeFlowService gitleeFlowService;
	
	@Autowired
	private FlowVersionService flowVersionService;
	
	private final List<Grammer> grammers = new ArrayList<Grammer>();
	
	@PostConstruct
	private void init(){
		for (FunctionExecutor executor : functionExecutors) {
			String function = executor.getFunctionPrefix();
			grammers.addAll(Grammer.findGrammers(executor.getClass(),function,function,true));
			Comment comment = executor.getClass().getAnnotation(Comment.class);
			Grammer grammer = new Grammer();
			if(comment!= null){
				grammer.setComment(comment.value());
			}
			grammer.setFunction(function);
			grammers.add(grammer);
		}
		
		for (FunctionExtension extension : functionExtensions) {
			String owner = extension.support().getSimpleName();
			grammers.addAll(Grammer.findGrammers(extension.getClass(),null,owner,true));
		}
		for (Grammerable grammerable : grammerables) {
			grammers.addAll(grammerable.grammers());
		}
	}
	
	/**
	 * 爬虫列表
	 * @param page 页数
	 * @param size 每页显示条数
	 * @return Page<GitleeFlow> 所有爬虫的列表页
	 */
	@RequestMapping("/list")
	public Page<GitleeFlow> list(@RequestParam(name = "page",defaultValue = "1")Integer page, @RequestParam(name = "limit",defaultValue = "1")Integer size,
			@RequestParam(name = "keyword", required = false) String keyword){
		return gitleeFlowService.findAll(PageRequest.of(page - 1, size,Sort.by(Direction.DESC,"createDate")), keyword);
	}

	/** 复制流程：名称加「副本」，新 id，enabled=0；返回新流程 id */
	@RequestMapping("/copy")
	public String copy(String id){
		return gitleeFlowService.copy(id).getId();
	}

	/** 导出流程 JSON：{name, cron, xml} */
	@RequestMapping("/export")
	public Map<String, Object> export(String id){
		return gitleeFlowService.exportFlow(id);
	}

	/** 导入流程 JSON {name, cron, xml} 创建流程（enabled=0）；返回新流程 id */
	@PostMapping("/import")
	public String importFlow(@RequestBody Map<String, Object> data){
		if(data == null){
			throw new IllegalArgumentException("导入内容不能为空");
		}
		Object sv = data.get("schemaVersion");
		if(sv != null){
			int version;
			try{ version = Integer.parseInt(String.valueOf(sv).split("\\.")[0]); }catch(Exception e){ version = 1; }
			if(version > 2){
				throw new IllegalArgumentException("schemaVersion=" + version + " 高于当前支持的 2，请升级系统后再导入");
			}
		}
		return gitleeFlowService.importFlow(
				data.get("name") == null ? null : data.get("name").toString(),
				data.get("cron") == null ? null : data.get("cron").toString(),
				data.get("xml") == null ? null : data.get("xml").toString()).getId();
	}
	
	@RequestMapping("/save")
	public String save(GitleeFlow gitleeFlow, String remark, HttpServletRequest req){
		gitleeFlowService.save(gitleeFlow, remark, currentUser(req));
		return gitleeFlow.getId();
	}
	
	/** 版本列表（版本号/时间/变更说明/操作人，不含 xml） */
	@RequestMapping("/versions")
	public java.util.List<java.util.Map<String,Object>> versions(String id){
		return flowVersionService.list(id);
	}
	/** 查看某版本（含 xml） */
	@RequestMapping("/version")
	public java.util.Map<String,Object> version(String id, int version){
		return flowVersionService.get(id, version);
	}
	/** 两版本 diff 摘要；to=0 表示与当前流程对比 */
	@RequestMapping("/version/diff")
	public java.util.Map<String,Object> versionDiff(String id, int from, @RequestParam(defaultValue="0") int to){
		String xmlFrom=(String)flowVersionService.get(id, from).get("xml");
		String xmlTo=to==0?gitleeFlowService.get(id).getXml():(String)flowVersionService.get(id, to).get("xml");
		java.util.Map<String,Object> d=FlowVersionService.diffSummary(xmlFrom, xmlTo);
		d.put("from", from); d.put("to", to);
		return d;
	}
	/** 一键回滚到某版本（回滚本身记为新版本），返回新版本号 */
	@PostMapping("/version/rollback")
	public java.util.Map<String,Object> versionRollback(String id, int version, HttpServletRequest req){
		int newVersion=flowVersionService.rollback(id, version, currentUser(req));
		return java.util.Map.of("ok", true, "newVersion", newVersion);
	}
	static String currentUser(HttpServletRequest req){
		jakarta.servlet.http.HttpSession s=req==null?null:req.getSession(false);
		Object u=s==null?null:s.getAttribute(AuthInterceptor.SESSION_USER);
		return u==null?"":String.valueOf(u);
	}
	
	@RequestMapping("/get")
	public GitleeFlow get(String id){
		return gitleeFlowService.get(id);
	}
	
	@RequestMapping("/other")
	public List<GitleeFlow> other(String id){
		if(StringUtils.isBlank(id)){
			return gitleeFlowService.selectFlows();
		}
		return gitleeFlowService.selectOtherFlows(id);
	}
	
	@RequestMapping("/remove")
	public void remove(String id){
		gitleeFlowService.remove(id);
	}
	
	@RequestMapping("/start")
	public void start(String id){
		gitleeFlowService.start(id);
	}
	
	@RequestMapping("/stop")
	public void stop(String id){
		gitleeFlowService.stop(id);
	}
	
	@RequestMapping("/run")
	public void run(String id){
		gitleeFlowService.run(id);
	}
	
	@RequestMapping("/cron")
	public void cron(String id,String cron){
		gitleeFlowService.resetCornExpression(id, cron);
	}
	
	@RequestMapping("/xml")
	public String xml(String id){
		return gitleeFlowService.get(id).getXml();
	}
	
	@RequestMapping("/shapes")
	public List<Shape> shapes(){
		return executors.stream().filter(e-> e.shape() !=null).map(executor -> executor.shape()).collect(Collectors.toList());
	}
	@RequestMapping("/grammers")
	public JsonBean<List<Grammer>> grammers(){
		return new JsonBean<>(this.grammers);
	}

	@GetMapping("/recent5TriggerTime")
	public List<String> getRecent5TriggerTime(String cron){
		return gitleeFlowService.getRecentTriggerTime(cron,5);
	}
}

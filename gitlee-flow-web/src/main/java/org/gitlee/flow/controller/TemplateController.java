package org.gitlee.flow.controller;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.service.GitleeFlowService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * 示例模板库一键导入（页面 templates.html）：
 * GET  /templates        -> JsonBean<List<{file,name,description,tags}>>
 * POST /templates/import?file=07-登录态采集.json -> JsonBean<{id,name}>（导入为停用状态流程）
 *
 * 模板文件打包在 classpath templates/ 下，与仓库 docs/templates/ 同名同内容
 * （docs 为源头，改模板时两处同步，见 docs/templates/README.md）；
 * 此前模板只能在列表页选文件导入，现补齐站内一键导入入口。
 * file 只接受下方白名单，防路径穿越；导入走 GitleeFlowService.importFlow（enabled=0）。
 * 写操作 import viewer 只读角色不可调用（AuthInterceptor MUTATING）。
 */
@RestController
@RequestMapping("/templates")
public class TemplateController {

	/** 白名单：文件名 -> 场景标签（名称/说明以模板 JSON 内为准，避免两处维护） */
	private static final Map<String, String> CATALOG = new LinkedHashMap<>();

	static {
		CATALOG.put("01-新闻列表采集.json", "列表采集 / 清洗去重");
		CATALOG.put("02-JSON接口采集.json", "JSON API / JSONPath");
		CATALOG.put("03-价格监控通知.json", "定时监控 / Webhook");
		CATALOG.put("04-导出CSV报表.json", "文件导出");
		CATALOG.put("05-分页循环采集.json", "分页循环");
		CATALOG.put("06-动态渲染增量采集.json", "浏览器渲染 / 增量去重");
		CATALOG.put("07-登录态采集.json", "登录态 / 选择器健康检查");
		CATALOG.put("08-参数化试跑.json", "参数化 / 单节点调试");
		CATALOG.put("09-数据出口API.json", "数据出口 API / 结构化输出");
	}

	private final GitleeFlowService flowService;

	public TemplateController(GitleeFlowService flowService) {
		this.flowService = flowService;
	}

	@GetMapping
	public JsonBean<List<Map<String, Object>>> list() {
		List<Map<String, Object>> result = new ArrayList<>();
		for (Map.Entry<String, String> entry : CATALOG.entrySet()) {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("file", entry.getKey());
			row.put("tags", entry.getValue());
			try {
				JSONObject template = load(entry.getKey());
				row.put("name", template.getString("name"));
				row.put("description", template.getString("description"));
			} catch (Exception e) {
				row.put("name", entry.getKey());
				row.put("description", "模板文件读取失败: " + e.getMessage());
			}
			result.add(row);
		}
		return new JsonBean<>(result);
	}

	@PostMapping("/import")
	public JsonBean<Map<String, Object>> importTemplate(@RequestParam String file) {
		if (!CATALOG.containsKey(file)) {
			return new JsonBean<>(0, "模板不存在: " + file);
		}
		try {
			JSONObject template = load(file);
			GitleeFlow flow = flowService.importFlow(
					template.getString("name"), template.getString("cron"), template.getString("xml"));
			Map<String, Object> result = new LinkedHashMap<>();
			result.put("id", flow.getId());
			result.put("name", flow.getName());
			return new JsonBean<>(result);
		} catch (Exception e) {
			return new JsonBean<>(0, "导入失败: " + e.getMessage());
		}
	}

	private JSONObject load(String file) throws Exception {
		ClassPathResource resource = new ClassPathResource("templates/" + file);
		try (InputStream in = resource.getInputStream()) {
			return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
	}
}

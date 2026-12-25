package org.gitlee.flow.controller;

import java.util.List;

import org.gitlee.flow.core.http.HeaderTemplates;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内置请求头模板接口（供前端下拉选择 header-template）。
 * GET /gitlee/header-templates        全部模板（含 random/none 说明项）
 * GET /gitlee/header-templates/{id}   单个模板
 */
@RestController
@RequestMapping("/gitlee/header-templates")
public class HeaderTemplateController {

	@GetMapping
	public JsonBean<List<HeaderTemplates.Template>> list() {
		return new JsonBean<>(HeaderTemplates.list());
	}

	@GetMapping("/{id}")
	public JsonBean<HeaderTemplates.Template> get(@PathVariable String id) {
		HeaderTemplates.Template template = HeaderTemplates.get(id);
		if (template == null) {
			return new JsonBean<>(0, "模板不存在: " + id);
		}
		return new JsonBean<>(template);
	}
}

package org.gitlee.flow.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.gitlee.flow.core.model.ProxyConfig;
import org.gitlee.flow.core.service.ProxyPoolService;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局代理池维护接口。enabled='1' 的条目与配置 gitlee.proxy.pool 合并后参与轮换；
 * 节点级代理池在节点属性 proxy-pool 中配置，不走此接口。密码出参不回显、入参留空表示不修改。
 *
 * GET  /gitlee/proxies                 列表（含脱敏 display）
 * POST /gitlee/proxies/save            新增/修改（JSON: id?,host,port,protocol,username,password,enabled,remark）
 * POST /gitlee/proxies/remove?id=      删除
 * POST /gitlee/proxies/enable?id=&enabled=1|0
 * GET  /gitlee/proxies/pool            当前全局池生效条目（脱敏）+ 轮换策略
 */
@RestController
@RequestMapping("/gitlee/proxies")
public class ProxyController {

	private final ProxyPoolService proxyPoolService;

	public ProxyController(ProxyPoolService proxyPoolService) {
		this.proxyPoolService = proxyPoolService;
	}

	@GetMapping
	public JsonBean<List<ProxyConfig>> list() {
		return new JsonBean<>(proxyPoolService.listAll());
	}

	@PostMapping("/save")
	public JsonBean<ProxyConfig> save(@RequestBody ProxyConfig config) {
		try {
			return new JsonBean<>(proxyPoolService.save(config));
		} catch (IllegalArgumentException e) {
			return new JsonBean<>(0, e.getMessage());
		}
	}

	@PostMapping("/remove")
	public JsonBean<Void> remove(@RequestParam String id) {
		proxyPoolService.remove(id);
		return new JsonBean<>(null);
	}

	@PostMapping("/enable")
	public JsonBean<ProxyConfig> enable(@RequestParam String id,
			@RequestParam(defaultValue = "1") String enabled) {
		try {
			return new JsonBean<>(proxyPoolService.setEnabled(id, "1".equals(enabled)));
		} catch (IllegalArgumentException e) {
			return new JsonBean<>(0, e.getMessage());
		}
	}

	@GetMapping("/pool")
	public JsonBean<Map<String, Object>> pool() {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("strategy", proxyPoolService.getConfigStrategy());
		result.put("proxies", proxyPoolService.globalPool().stream().map(p -> p.display()).toList());
		return new JsonBean<>(result);
	}
}

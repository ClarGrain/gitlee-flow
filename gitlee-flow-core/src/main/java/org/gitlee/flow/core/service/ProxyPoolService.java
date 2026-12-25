package org.gitlee.flow.core.service;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.ProxyConfig;
import org.gitlee.flow.core.repository.ProxyConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 代理池：全局池 = 数据库 sp_proxy 中 enabled='1' 的条目 + 配置 gitlee.proxy.pool；
 * 节点级池 = 节点/全局(root) 的 proxy-pool 文本（每行/逗号/分号分隔）。
 * 轮换策略 round-robin（默认）/ random，节点 proxy-strategy 可覆盖全局 gitlee.proxy.strategy。
 * 单条代理格式：host:port | http://host:port | http://user:pass@host:port | socks5://host:port
 */
@Service
public class ProxyPoolService {

	private static final Logger log = LoggerFactory.getLogger(ProxyPoolService.class);

	public record ProxyEntry(String protocol, String host, int port, String username, String password) {

		public Proxy toProxy() {
			Proxy.Type type = protocol != null && protocol.toLowerCase().startsWith("socks")
					? Proxy.Type.SOCKS : Proxy.Type.HTTP;
			return new Proxy(type, new InetSocketAddress(host, port));
		}

		/** 脱敏展示：密码不回显 */
		public String display() {
			StringBuilder sb = new StringBuilder();
			sb.append(protocol == null ? "http" : protocol).append("://");
			if (StringUtils.isNotBlank(username)) {
				sb.append(username).append(":***@");
			}
			return sb.append(host).append(":").append(port).toString();
		}
	}

	private final ProxyConfigRepository repository;

	/** 配置文件里的全局代理列表（逗号/分号/换行分隔），与 DB 池合并 */
	@Value("${gitlee.proxy.pool:}")
	private String configPool;

	@Value("${gitlee.proxy.strategy:round-robin}")
	private String configStrategy;

	/** 轮换计数器：key = 池内容指纹（全局池用固定 key），保证同一池内严格轮换 */
	private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

	public ProxyPoolService(ProxyConfigRepository repository) {
		this.repository = repository;
	}

	// ---------- 解析 ----------

	/** 解析单条代理，格式不合法返回 null。 */
	public static ProxyEntry parse(String text) {
		if (StringUtils.isBlank(text)) {
			return null;
		}
		String value = text.trim();
		String protocol = "http";
		int schemeIdx = value.indexOf("://");
		if (schemeIdx > 0) {
			protocol = value.substring(0, schemeIdx).toLowerCase();
			value = value.substring(schemeIdx + 3);
		}
		String username = null;
		String password = null;
		int atIdx = value.lastIndexOf('@');
		if (atIdx > 0) {
			String auth = value.substring(0, atIdx);
			value = value.substring(atIdx + 1);
			int colon = auth.indexOf(':');
			if (colon >= 0) {
				username = auth.substring(0, colon);
				password = auth.substring(colon + 1);
			} else {
				username = auth;
			}
		}
		int slash = value.indexOf('/');
		if (slash >= 0) {
			value = value.substring(0, slash);
		}
		int portIdx = value.lastIndexOf(':');
		if (portIdx <= 0 || portIdx == value.length() - 1) {
			return null;
		}
		String host = value.substring(0, portIdx).trim();
		try {
			int port = Integer.parseInt(value.substring(portIdx + 1).trim());
			if (host.isEmpty() || port <= 0 || port > 65535) {
				return null;
			}
			return new ProxyEntry(protocol, host, port, username, password);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** 解析多条（换行/逗号/分号分隔），跳过空行与不合法行。 */
	public static List<ProxyEntry> parseList(String text) {
		List<ProxyEntry> result = new ArrayList<>();
		if (StringUtils.isBlank(text)) {
			return result;
		}
		for (String part : text.split("[\\r\\n,;]+")) {
			ProxyEntry entry = parse(part);
			if (entry != null) {
				result.add(entry);
			} else if (StringUtils.isNotBlank(part)) {
				log.warn("代理格式不合法，已跳过: {}", part.trim());
			}
		}
		return result;
	}

	// ---------- 选代理 ----------

	/** 从给定列表按策略选一条；列表为空返回 null。poolKey 相同则共享轮换计数。 */
	public ProxyEntry pick(List<ProxyEntry> pool, String strategy, String poolKey) {
		if (pool == null || pool.isEmpty()) {
			return null;
		}
		if (pool.size() == 1) {
			return pool.get(0);
		}
		String effective = StringUtils.isBlank(strategy) ? configStrategy : strategy.trim();
		if ("random".equalsIgnoreCase(effective)) {
			return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
		}
		AtomicInteger counter = counters.computeIfAbsent(poolKey, k -> new AtomicInteger());
		int index = Math.floorMod(counter.getAndIncrement(), pool.size());
		return pool.get(index);
	}

	/** 节点级池文本选一条（poolKey 用文本指纹，同一节点配置轮换）。 */
	public ProxyEntry pickFromText(String poolText, String strategy) {
		List<ProxyEntry> pool = parseList(poolText);
		if (pool.isEmpty()) {
			return null;
		}
		return pick(pool, strategy, "text:" + poolText.hashCode());
	}

	/** 全局池当前全部条目（DB enabled + 配置），DB 不可用时只用配置。 */
	public List<ProxyEntry> globalPool() {
		List<ProxyEntry> result = new ArrayList<>();
		try {
			for (ProxyConfig config : repository.findByEnabledOrderByCreateDateAsc("1")) {
				if (StringUtils.isNotBlank(config.getHost()) && config.getPort() != null) {
					result.add(new ProxyEntry(
							StringUtils.defaultIfBlank(config.getProtocol(), "http"),
							config.getHost(), config.getPort(), config.getUsername(), config.getPassword()));
				}
			}
		} catch (Exception e) {
			log.warn("读取全局代理池(DB)失败，仅使用配置代理: {}", e.getMessage());
		}
		result.addAll(parseList(configPool));
		return result;
	}

	/** 从全局池选一条，无可用代理返回 null（直连）。 */
	public ProxyEntry pickGlobal(String strategy) {
		return pick(globalPool(), strategy, "global");
	}

	public String getConfigStrategy() {
		return configStrategy;
	}

	// ---------- CRUD（全局池维护） ----------

	public List<ProxyConfig> listAll() {
		return repository.findAll();
	}

	@Transactional
	public ProxyConfig save(ProxyConfig config) {
		if (StringUtils.isBlank(config.getHost()) || config.getPort() == null) {
			throw new IllegalArgumentException("host 与 port 必填");
		}
		if (StringUtils.isBlank(config.getProtocol())) {
			config.setProtocol("http");
		}
		if (StringUtils.isBlank(config.getEnabled())) {
			config.setEnabled("1");
		}
		if (StringUtils.isBlank(config.getId())) {
			config.setId(UUID.randomUUID().toString().replace("-", ""));
			config.setCreateDate(new Date());
			return repository.save(config);
		}
		ProxyConfig existing = repository.findById(config.getId())
				.orElseThrow(() -> new IllegalArgumentException("代理不存在: " + config.getId()));
		existing.setHost(config.getHost());
		existing.setPort(config.getPort());
		existing.setProtocol(config.getProtocol());
		existing.setUsername(config.getUsername());
		// 密码留空表示不修改（接口出参不回显密码）
		if (StringUtils.isNotBlank(config.getPassword())) {
			existing.setPassword(config.getPassword());
		}
		existing.setEnabled(config.getEnabled());
		existing.setRemark(config.getRemark());
		return repository.save(existing);
	}

	@Transactional
	public void remove(String id) {
		repository.deleteById(id);
	}

	@Transactional
	public ProxyConfig setEnabled(String id, boolean enabled) {
		ProxyConfig existing = repository.findById(id)
				.orElseThrow(() -> new IllegalArgumentException("代理不存在: " + id));
		existing.setEnabled(enabled ? "1" : "0");
		return repository.save(existing);
	}
}

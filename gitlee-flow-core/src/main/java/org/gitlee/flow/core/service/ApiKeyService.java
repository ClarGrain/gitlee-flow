package org.gitlee.flow.core.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.gitlee.flow.core.model.ApiKey;
import org.gitlee.flow.core.repository.ApiKeyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 只读 API Key：创建/轮换时明文只返回一次，库里只存 SHA-256 哈希；
 * 可禁用；校验带每分钟限速（超限由调用方返回 429）；使用记审计（拦截器侧）。
 */
@Service
public class ApiKeyService {

	private final ApiKeyRepository repository;
	private final SecureRandom random = new SecureRandom();
	/** keyId -> [窗口分钟, 计数] */
	private final Map<String, long[]> rateWindows = new ConcurrentHashMap<>();
	private final Map<String, AtomicInteger> rateCounts = new ConcurrentHashMap<>();

	public ApiKeyService(ApiKeyRepository repository) {
		this.repository = repository;
	}

	@Transactional
	public Map<String, Object> create(String name, Integer rateLimitPerMin) {
		ApiKey key = new ApiKey();
		key.setId(UUID.randomUUID().toString().replace("-", ""));
		key.setName(name == null || name.isBlank() ? "api-key" : name.trim());
		String plain = generatePlain();
		key.setKeyHash(hash(plain));
		key.setEnabled("1");
		key.setRateLimitPerMin(rateLimitPerMin == null || rateLimitPerMin <= 0 ? 60 : rateLimitPerMin);
		key.setCreateDate(new Date());
		repository.save(key);
		Map<String, Object> result = view(key);
		result.put("apiKey", plain);
		result.put("note", "明文只显示一次，请妥善保存");
		return result;
	}

	/** 轮换：旧 key 立即失效，返回新明文（只显示一次） */
	@Transactional
	public Map<String, Object> rotate(String id) {
		ApiKey key = repository.findById(id).orElse(null);
		if (key == null) {
			return null;
		}
		String plain = generatePlain();
		key.setKeyHash(hash(plain));
		repository.save(key);
		Map<String, Object> result = view(key);
		result.put("apiKey", plain);
		result.put("note", "明文只显示一次，旧 key 已失效");
		return result;
	}

	@Transactional
	public boolean setEnabled(String id, boolean enabled) {
		ApiKey key = repository.findById(id).orElse(null);
		if (key == null) {
			return false;
		}
		key.setEnabled(enabled ? "1" : "0");
		repository.save(key);
		return true;
	}

	public List<Map<String, Object>> list() {
		return repository.findAll().stream().map(ApiKeyService::view).toList();
	}

	public static Map<String, Object> view(ApiKey key) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("id", key.getId());
		view.put("name", key.getName());
		view.put("enabled", "1".equals(key.getEnabled()));
		view.put("rateLimitPerMin", key.getRateLimitPerMin());
		view.put("createDate", key.getCreateDate());
		view.put("lastUsedDate", key.getLastUsedDate());
		return view;
	}

	/**
	 * 校验明文 key：返回 ApiKey（有效且未超限速）；无效/禁用返回 null；
	 * 超限速抛 RateLimitException（调用方转 429）。
	 */
	@Transactional
	public ApiKey authenticate(String plain) {
		if (plain == null || plain.isBlank()) {
			return null;
		}
		ApiKey key = repository.findByKeyHash(hash(plain.trim())).orElse(null);
		if (key == null || !"1".equals(key.getEnabled())) {
			return null;
		}
		long minute = System.currentTimeMillis() / 60000L;
		long[] window = rateWindows.computeIfAbsent(key.getId(), k -> new long[] { minute });
		AtomicInteger count = rateCounts.computeIfAbsent(key.getId(), k -> new AtomicInteger());
		synchronized (window) {
			if (window[0] != minute) {
				window[0] = minute;
				count.set(0);
			}
		}
		int limit = key.getRateLimitPerMin() == null || key.getRateLimitPerMin() <= 0 ? 60 : key.getRateLimitPerMin();
		if (count.incrementAndGet() > limit) {
			throw new RateLimitException("API Key 限速：每分钟最多 " + limit + " 次");
		}
		key.setLastUsedDate(new Date());
		repository.save(key);
		return key;
	}

	public static class RateLimitException extends RuntimeException {
		public RateLimitException(String message) { super(message); }
	}

	private String generatePlain() {
		byte[] bytes = new byte[24];
		random.nextBytes(bytes);
		return "gf_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	public static String hash(String plain) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(plain.getBytes(StandardCharsets.UTF_8));
			StringBuilder sb = new StringBuilder();
			for (byte b : digest) {
				sb.append(String.format("%02x", b));
			}
			return sb.toString();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}

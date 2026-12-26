package org.gitlee.flow.core.ai;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.AiConfig;
import org.gitlee.flow.core.repository.AiConfigRepository;
import org.gitlee.flow.core.service.CredentialCrypto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 配置服务：单例行（id=default）的读写。
 * API Key 用现有 CredentialCrypto 加密落库、永不回显：view() 只回 hasApiKey，
 * 明文只在进程内经 plainApiKey() 给 LlmClient 用，绝不进任何接口响应。
 * save 语义：apiKey 空/缺失=保留已存 Key；clearApiKey=true（且未给新 Key）=清除；
 * apiKey 非空=加密覆盖（未配置 GF_CREDENTIAL_KEY 时 CredentialCrypto fail-closed 抛错）。
 * mode()：enabled 且 provider!=local 且有 Key 且 baseUrl/model 齐全 => "llm"，否则 "local"。
 */
@Service
public class AiConfigService {

	public static final String MODE_LLM = "llm";
	public static final String MODE_LOCAL = "local";
	public static final int DEFAULT_TIMEOUT_MS = 30000;
	public static final int MIN_TIMEOUT_MS = 1000;
	public static final int MAX_TIMEOUT_MS = 120000;

	private final AiConfigRepository repo;
	private final CredentialCrypto crypto;

	public AiConfigService(AiConfigRepository repo, CredentialCrypto crypto) {
		this.repo = repo;
		this.crypto = crypto;
	}

	/** 当前配置（单例行不存在时返回未落库的默认配置：禁用 + local）。 */
	public AiConfig get() {
		if (repo == null) {
			return new AiConfig();
		}
		return repo.findById(AiConfig.SINGLETON_ID).orElseGet(AiConfig::new);
	}

	/**
	 * 保存配置，params 兼容前端命名：enabled / provider / baseUrl（或 base_url）/
	 * model / apiKey / clearApiKey / timeoutMs（或 timeout_ms）。缺失字段保留原值。
	 * 返回 view()（不含 Key 明文/密文）。
	 */
	@Transactional
	public Map<String, Object> save(Map<String, Object> params) {
		Map<String, Object> p = params == null ? Map.of() : params;
		AiConfig cfg = get();
		cfg.setId(AiConfig.SINGLETON_ID);
		if (p.containsKey("enabled")) {
			cfg.setEnabled(toBoolean(p.get("enabled"), Boolean.TRUE.equals(cfg.getEnabled())));
		}
		if (p.containsKey("provider")) {
			String provider = StringUtils.trimToNull(str(p.get("provider")));
			cfg.setProvider(provider == null ? AiConfig.PROVIDER_LOCAL : provider.toLowerCase(Locale.ROOT));
		}
		if (p.containsKey("baseUrl") || p.containsKey("base_url")) {
			String baseUrl = StringUtils.trimToNull(str(p.containsKey("baseUrl") ? p.get("baseUrl") : p.get("base_url")));
			cfg.setBaseUrl(baseUrl == null ? null : stripTrailingSlash(baseUrl));
		}
		if (p.containsKey("model")) {
			cfg.setModel(StringUtils.trimToNull(str(p.get("model"))));
		}
		if (p.containsKey("timeoutMs") || p.containsKey("timeout_ms")) {
			Object v = p.containsKey("timeoutMs") ? p.get("timeoutMs") : p.get("timeout_ms");
			cfg.setTimeoutMs(clampTimeout(toInt(v, DEFAULT_TIMEOUT_MS)));
		}
		String apiKey = StringUtils.trimToNull(str(p.get("apiKey")));
		if (apiKey != null) {
			// 未配置加密密钥时 encrypt 抛 IllegalStateException（fail-closed），不落明文
			cfg.setApiKeyCipher(crypto.encrypt(apiKey));
		} else if (toBoolean(p.get("clearApiKey"), false)) {
			cfg.setApiKeyCipher(null);
		}
		// apiKey 空且未要求清除 => 保留已存密文（前端回显不了 Key，这是唯一不丢 Key 的语义）
		cfg.setUpdateDate(new Date());
		repo.save(cfg);
		return view(cfg);
	}

	/** 前端视图：永不含 Key 明文/密文，只回 hasApiKey。 */
	public Map<String, Object> view() {
		return view(get());
	}

	public Map<String, Object> view(AiConfig cfg) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("enabled", Boolean.TRUE.equals(cfg.getEnabled()));
		m.put("provider", StringUtils.defaultIfBlank(cfg.getProvider(), AiConfig.PROVIDER_LOCAL));
		m.put("baseUrl", cfg.getBaseUrl());
		m.put("model", cfg.getModel());
		m.put("hasApiKey", StringUtils.isNotBlank(cfg.getApiKeyCipher()));
		m.put("timeoutMs", clampTimeout(cfg.getTimeoutMs() == null ? DEFAULT_TIMEOUT_MS : cfg.getTimeoutMs()));
		m.put("mode", modeOf(cfg));
		m.put("cryptoKeyConfigured", crypto != null && crypto.isKeyConfigured());
		return m;
	}

	/** 当前模式："llm"（可调大模型）或 "local"（本地规则）。 */
	public String mode() {
		return modeOf(get());
	}

	public boolean llmAvailable() {
		return MODE_LLM.equals(mode());
	}

	/** 纯逻辑判定（可单测）：enabled 且 provider!=local 且有 Key 且 baseUrl/model 齐全 => llm。 */
	public static String modeOf(AiConfig cfg) {
		if (cfg == null || !Boolean.TRUE.equals(cfg.getEnabled())) {
			return MODE_LOCAL;
		}
		String provider = StringUtils.trimToEmpty(cfg.getProvider()).toLowerCase(Locale.ROOT);
		if (provider.isEmpty() || AiConfig.PROVIDER_LOCAL.equals(provider)) {
			return MODE_LOCAL;
		}
		if (StringUtils.isBlank(cfg.getApiKeyCipher())
				|| StringUtils.isBlank(cfg.getBaseUrl())
				|| StringUtils.isBlank(cfg.getModel())) {
			return MODE_LOCAL;
		}
		return MODE_LLM;
	}

	/**
	 * 解密后的 API Key 明文：仅供 LlmClient 在进程内组装 Authorization 头，
	 * 调用方绝不能把它写进响应/日志/流程变量。未保存 Key 时返回 null。
	 */
	public String plainApiKey() {
		AiConfig cfg = get();
		if (StringUtils.isBlank(cfg.getApiKeyCipher())) {
			return null;
		}
		return crypto.decrypt(cfg.getApiKeyCipher());
	}

	public static int clampTimeout(int timeoutMs) {
		return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, timeoutMs));
	}

	static String stripTrailingSlash(String s) {
		String r = s.trim();
		while (r.endsWith("/")) {
			r = r.substring(0, r.length() - 1);
		}
		return r;
	}

	private static String str(Object v) {
		return v == null ? null : String.valueOf(v);
	}

	private static boolean toBoolean(Object v, boolean dflt) {
		if (v == null) {
			return dflt;
		}
		if (v instanceof Boolean b) {
			return b;
		}
		if (v instanceof Number n) {
			return n.intValue() != 0;
		}
		String s = String.valueOf(v).trim();
		if ("1".equals(s) || "true".equalsIgnoreCase(s) || "yes".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s)) {
			return true;
		}
		if ("0".equals(s) || "false".equalsIgnoreCase(s) || "no".equalsIgnoreCase(s) || "off".equalsIgnoreCase(s)) {
			return false;
		}
		return dflt;
	}

	private static int toInt(Object v, int dflt) {
		if (v instanceof Number n) {
			return n.intValue();
		}
		try {
			return v == null ? dflt : Integer.parseInt(String.valueOf(v).trim());
		} catch (NumberFormatException e) {
			return dflt;
		}
	}
}

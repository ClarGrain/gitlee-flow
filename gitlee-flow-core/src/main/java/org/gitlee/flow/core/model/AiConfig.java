package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * AI 配置（sp_ai_config，单例 id=default）：OpenAI 兼容接口的连接参数。
 * provider=local（或未启用/未配齐 key、baseUrl、model）时全部走本地规则，
 * 否则走 LLM（见 AiConfigService.mode()）。
 * api_key_cipher 为 CredentialCrypto 的 AES-GCM 密文，接口永不回显明文/密文，
 * 前端只通过 hasApiKey 知道是否已保存（见 AiConfigService.view()）。
 */
@Entity
@Table(name = "sp_ai_config")
public class AiConfig {

	/** 单例主键 */
	public static final String SINGLETON_ID = "default";

	/** 本地规则模式的 provider 名 */
	public static final String PROVIDER_LOCAL = "local";

	@Id
	@Column(name = "id", length = 32)
	private String id = SINGLETON_ID;

	/** 是否启用 LLM（false=一律本地规则） */
	@Column(name = "enabled")
	private Boolean enabled = Boolean.FALSE;

	/** 提供方标识：local=本地规则；其余任意值（如 openai/deepseek/qwen）都按 OpenAI 兼容协议调用 */
	@Column(name = "provider", length = 64)
	private String provider = PROVIDER_LOCAL;

	/** OpenAI 兼容接口基址，如 https://api.openai.com/v1（不带 /chat/completions 后缀亦可） */
	@Column(name = "base_url", length = 512)
	private String baseUrl;

	/** 模型名，如 gpt-4o-mini / deepseek-chat */
	@Column(name = "model", length = 128)
	private String model;

	/** API Key 密文（CredentialCrypto 加密），永不回显 */
	@JsonIgnore
	@Column(name = "api_key_cipher", columnDefinition = "longtext")
	private String apiKeyCipher;

	/** LLM 调用超时（毫秒），默认 30000 */
	@Column(name = "timeout_ms")
	private Integer timeoutMs = 30000;

	@Column(name = "update_date")
	private Date updateDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public Boolean getEnabled() { return enabled; }
	public void setEnabled(Boolean enabled) { this.enabled = enabled; }
	public String getProvider() { return provider; }
	public void setProvider(String provider) { this.provider = provider; }
	public String getBaseUrl() { return baseUrl; }
	public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
	public String getModel() { return model; }
	public void setModel(String model) { this.model = model; }
	@JsonIgnore
	public String getApiKeyCipher() { return apiKeyCipher; }
	public void setApiKeyCipher(String apiKeyCipher) { this.apiKeyCipher = apiKeyCipher; }
	public Integer getTimeoutMs() { return timeoutMs; }
	public void setTimeoutMs(Integer timeoutMs) { this.timeoutMs = timeoutMs; }
	public Date getUpdateDate() { return updateDate; }
	public void setUpdateDate(Date updateDate) { this.updateDate = updateDate; }
}

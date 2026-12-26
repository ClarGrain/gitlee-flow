package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 告警规则（sp_alert_rule）。
 * flowId 为空表示全部流程；type: FAILURE_RATE（窗口内失败率%）/ CONSECUTIVE_FAILURES（连续失败次数）；
 * threshold 对 FAILURE_RATE 是百分比（0~100），对 CONSECUTIVE_FAILURES 是次数；
 * enabled: '1' 启用 / '0' 停用；cooldownMinutes 内同规则同流程不重复生成告警。
 */
@Entity
@Table(name = "sp_alert_rule")
public class AlertRule {

	public static final String TYPE_FAILURE_RATE = "FAILURE_RATE";
	public static final String TYPE_CONSECUTIVE_FAILURES = "CONSECUTIVE_FAILURES";

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "name", length = 128)
	private String name;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "type", length = 32)
	private String type;

	@Column(name = "threshold")
	private Double threshold;

	@Column(name = "window_minutes")
	private Integer windowMinutes;

	@Column(name = "min_samples")
	private Integer minSamples;

	@Column(name = "webhook_url", length = 512)
	private String webhookUrl;

	@Column(name = "enabled", length = 1)
	private String enabled = "1";

	@Column(name = "cooldown_minutes")
	private Integer cooldownMinutes;

	@Column(name = "create_date")
	private Date createDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getName() { return name; }
	public void setName(String name) { this.name = name; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getType() { return type; }
	public void setType(String type) { this.type = type; }
	public Double getThreshold() { return threshold; }
	public void setThreshold(Double threshold) { this.threshold = threshold; }
	public Integer getWindowMinutes() { return windowMinutes; }
	public void setWindowMinutes(Integer windowMinutes) { this.windowMinutes = windowMinutes; }
	public Integer getMinSamples() { return minSamples; }
	public void setMinSamples(Integer minSamples) { this.minSamples = minSamples; }
	public String getWebhookUrl() { return webhookUrl; }
	public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }
	public String getEnabled() { return enabled; }
	public void setEnabled(String enabled) { this.enabled = enabled; }
	public Integer getCooldownMinutes() { return cooldownMinutes; }
	public void setCooldownMinutes(Integer cooldownMinutes) { this.cooldownMinutes = cooldownMinutes; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 选择器健康检查记录（sp_selector_health_record）：每次检查每个选择器落一行。
 * status: OK 正常 / ZERO 0 匹配 / DROP 匹配数骤降 / ERROR 抓取或解析失败 / SKIPPED 跳过（如 URL 含未解析参数）；
 * triggerType: MANUAL 手动 / SCHEDULED 定时。异常只生成告警中心记录待人工确认，绝不自动修改流程。
 */
@Entity
@Table(name = "sp_selector_health_record")
public class SelectorHealthRecord {

	public static final String STATUS_OK = "OK";
	public static final String STATUS_ZERO = "ZERO";
	public static final String STATUS_DROP = "DROP";
	public static final String STATUS_ERROR = "ERROR";
	public static final String STATUS_SKIPPED = "SKIPPED";
	public static final String TRIGGER_MANUAL = "MANUAL";
	public static final String TRIGGER_SCHEDULED = "SCHEDULED";

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "flow_name", length = 128)
	private String flowName;

	@Column(name = "node_id", length = 64)
	private String nodeId;

	@Column(name = "node_name", length = 128)
	private String nodeName;

	/** CSS 选择器或 XPath 原文 */
	@Column(name = "selector", length = 512)
	private String selector;

	/** CSS / XPATH */
	@Column(name = "selector_type", length = 16)
	private String selectorType;

	@Column(name = "url", length = 1024)
	private String url;

	/** 本次匹配数；ERROR/SKIPPED 时为 null */
	@Column(name = "match_count")
	private Integer matchCount;

	/** 基线：同流程同选择器最近若干次有效匹配数中位数；无历史时为 null */
	@Column(name = "baseline_count")
	private Integer baselineCount;

	@Column(name = "status", length = 16)
	private String status;

	@Column(name = "message", length = 1024)
	private String message;

	@Column(name = "trigger_type", length = 16)
	private String triggerType;

	/** 异常时生成的告警中心记录 id（冷却期内复用未确认告警时为该告警 id）；正常时为 null */
	@Column(name = "alert_record_id", length = 32)
	private String alertRecordId;

	@Column(name = "create_date")
	private Date createDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getFlowName() { return flowName; }
	public void setFlowName(String flowName) { this.flowName = flowName; }
	public String getNodeId() { return nodeId; }
	public void setNodeId(String nodeId) { this.nodeId = nodeId; }
	public String getNodeName() { return nodeName; }
	public void setNodeName(String nodeName) { this.nodeName = nodeName; }
	public String getSelector() { return selector; }
	public void setSelector(String selector) { this.selector = selector; }
	public String getSelectorType() { return selectorType; }
	public void setSelectorType(String selectorType) { this.selectorType = selectorType; }
	public String getUrl() { return url; }
	public void setUrl(String url) { this.url = url; }
	public Integer getMatchCount() { return matchCount; }
	public void setMatchCount(Integer matchCount) { this.matchCount = matchCount; }
	public Integer getBaselineCount() { return baselineCount; }
	public void setBaselineCount(Integer baselineCount) { this.baselineCount = baselineCount; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
	public String getMessage() { return message; }
	public void setMessage(String message) { this.message = message; }
	public String getTriggerType() { return triggerType; }
	public void setTriggerType(String triggerType) { this.triggerType = triggerType; }
	public String getAlertRecordId() { return alertRecordId; }
	public void setAlertRecordId(String alertRecordId) { this.alertRecordId = alertRecordId; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

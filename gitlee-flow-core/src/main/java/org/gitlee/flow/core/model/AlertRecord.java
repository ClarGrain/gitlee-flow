package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 告警记录（sp_alert_record）：规则触发时落一行。
 * status: OPEN（未处理）/ ACK（已确认）；notified: '1' webhook 通知成功 / '0' 未通知或通知失败；
 * level: WARN / CRITICAL（失败率>=80% 或连续失败>=阈值2倍时为 CRITICAL）。
 */
@Entity
@Table(name = "sp_alert_record")
public class AlertRecord {

	public static final String STATUS_OPEN = "OPEN";
	public static final String STATUS_ACK = "ACK";
	public static final String LEVEL_WARN = "WARN";
	public static final String LEVEL_CRITICAL = "CRITICAL";

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "rule_id", length = 32)
	private String ruleId;

	@Column(name = "rule_name", length = 128)
	private String ruleName;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "flow_name", length = 128)
	private String flowName;

	@Column(name = "level", length = 16)
	private String level;

	@Column(name = "message", length = 1024)
	private String message;

	@Column(name = "status", length = 16)
	private String status = STATUS_OPEN;

	@Column(name = "notified", length = 1)
	private String notified = "0";

	@Column(name = "create_date")
	private Date createDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getRuleId() { return ruleId; }
	public void setRuleId(String ruleId) { this.ruleId = ruleId; }
	public String getRuleName() { return ruleName; }
	public void setRuleName(String ruleName) { this.ruleName = ruleName; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getFlowName() { return flowName; }
	public void setFlowName(String flowName) { this.flowName = flowName; }
	public String getLevel() { return level; }
	public void setLevel(String level) { this.level = level; }
	public String getMessage() { return message; }
	public void setMessage(String message) { this.message = message; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
	public String getNotified() { return notified; }
	public void setNotified(String notified) { this.notified = notified; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

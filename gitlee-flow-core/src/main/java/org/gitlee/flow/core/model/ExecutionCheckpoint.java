package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

/**
 * 断点续爬 checkpoint：流程执行失败/被停止时保存上下文快照，
 * 运行记录「续跑」从失败节点（failedNodeId）带快照变量继续执行，
 * 上游已完成节点不重跑；循环节点按 loopProgressJson 记录的迭代下标续跑。
 * status: READY 可续跑 / CONSUMED 已续跑（resumedExecutionId 为续跑产生的执行记录）。
 * variablesJson 只含可 JSON 序列化的变量；resp 等复杂对象不入快照，
 * 续跑时用 snapshotHtml + statusCode 重建 resp（见 VariableCodec）。
 */
@Entity
@Table(name = "sp_execution_checkpoint")
public class ExecutionCheckpoint {

	public static final String STATUS_READY = "READY";
	public static final String STATUS_CONSUMED = "CONSUMED";

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "execution_id", length = 32)
	private String executionId;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "flow_name", length = 128)
	private String flowName;

	@Lob
	@Column(name = "flow_xml")
	private String flowXml;

	@Column(name = "status", length = 16)
	private String status;

	@Column(name = "failed_node_id", length = 64)
	private String failedNodeId;

	@Column(name = "failed_node_name", length = 128)
	private String failedNodeName;

	@Lob
	@Column(name = "variables_json")
	private String variablesJson;

	@Lob
	@Column(name = "completed_nodes_json")
	private String completedNodesJson;

	@Lob
	@Column(name = "loop_progress_json")
	private String loopProgressJson;

	@Lob
	@Column(name = "error_message")
	private String errorMessage;

	@Column(name = "failure_category", length = 32)
	private String failureCategory;

	@Column(name = "status_code")
	private Integer statusCode;

	@Lob
	@Column(name = "snapshot_html")
	private String snapshotHtml;

	/** 游标：循环进度即游标（nodeId->[当前下标,总数]），与 loopProgressJson 同源冗余便于查询 */
	@Lob
	@Column(name = "cursor_json")
	private String cursorJson;

	@Column(name = "success_count")
	private Integer successCount;

	@Column(name = "failure_count")
	private Integer failureCount;

	/** 失败队列 JSON：[{nodeId,nodeName,loopIndex,error}]，resume 模式 retry_failed_queue 用 */
	@Lob
	@Column(name = "failed_queue_json")
	private String failedQueueJson;

	/** 续跑租约：防双跑，租约未过期时拒绝第二个 resume */
	@Column(name = "lease_owner", length = 64)
	private String leaseOwner;

	@Column(name = "lease_until")
	private Date leaseUntil;

	/**
	 * 租约 fencing token（单调递增版本号）：每次抢占/释放/消费都 +1。
	 * 续期、释放、写 checkpoint（markConsumed）必须带抢占时拿到的 token 做 CAS，
	 * 租约过期被他人抢占后旧持有者的 token 即失效，不能再写。
	 */
	@Column(name = "lease_version")
	private Long leaseVersion;

	@Column(name = "resumed_execution_id", length = 32)
	private String resumedExecutionId;

	@Column(name = "create_date")
	private Date createDate;

	@Column(name = "update_date")
	private Date updateDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getExecutionId() { return executionId; }
	public void setExecutionId(String executionId) { this.executionId = executionId; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getFlowName() { return flowName; }
	public void setFlowName(String flowName) { this.flowName = flowName; }
	public String getFlowXml() { return flowXml; }
	public void setFlowXml(String flowXml) { this.flowXml = flowXml; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
	public String getFailedNodeId() { return failedNodeId; }
	public void setFailedNodeId(String failedNodeId) { this.failedNodeId = failedNodeId; }
	public String getFailedNodeName() { return failedNodeName; }
	public void setFailedNodeName(String failedNodeName) { this.failedNodeName = failedNodeName; }
	public String getVariablesJson() { return variablesJson; }
	public void setVariablesJson(String variablesJson) { this.variablesJson = variablesJson; }
	public String getCompletedNodesJson() { return completedNodesJson; }
	public void setCompletedNodesJson(String completedNodesJson) { this.completedNodesJson = completedNodesJson; }
	public String getLoopProgressJson() { return loopProgressJson; }
	public void setLoopProgressJson(String loopProgressJson) { this.loopProgressJson = loopProgressJson; }
	public String getErrorMessage() { return errorMessage; }
	public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
	public String getFailureCategory() { return failureCategory; }
	public void setFailureCategory(String failureCategory) { this.failureCategory = failureCategory; }
	public Integer getStatusCode() { return statusCode; }
	public void setStatusCode(Integer statusCode) { this.statusCode = statusCode; }
	public String getSnapshotHtml() { return snapshotHtml; }
	public void setSnapshotHtml(String snapshotHtml) { this.snapshotHtml = snapshotHtml; }
	public String getCursorJson() { return cursorJson; }
	public void setCursorJson(String cursorJson) { this.cursorJson = cursorJson; }
	public Integer getSuccessCount() { return successCount; }
	public void setSuccessCount(Integer successCount) { this.successCount = successCount; }
	public Integer getFailureCount() { return failureCount; }
	public void setFailureCount(Integer failureCount) { this.failureCount = failureCount; }
	public String getFailedQueueJson() { return failedQueueJson; }
	public void setFailedQueueJson(String failedQueueJson) { this.failedQueueJson = failedQueueJson; }
	public String getLeaseOwner() { return leaseOwner; }
	public void setLeaseOwner(String leaseOwner) { this.leaseOwner = leaseOwner; }
	public Date getLeaseUntil() { return leaseUntil; }
	public void setLeaseUntil(Date leaseUntil) { this.leaseUntil = leaseUntil; }
	public Long getLeaseVersion() { return leaseVersion; }
	public void setLeaseVersion(Long leaseVersion) { this.leaseVersion = leaseVersion; }
	public String getResumedExecutionId() { return resumedExecutionId; }
	public void setResumedExecutionId(String resumedExecutionId) { this.resumedExecutionId = resumedExecutionId; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
	public Date getUpdateDate() { return updateDate; }
	public void setUpdateDate(Date updateDate) { this.updateDate = updateDate; }
}

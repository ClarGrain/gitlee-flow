package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

/**
 * 执行输出行落库（数据出口）：每次执行的输出节点行逐行保存，
 * 供按流程/执行记录查询 JSON 与下载 CSV。dataJson 为该行字段名->值的 JSON 对象。
 */
@Entity
@Table(name = "sp_execution_output")
public class ExecutionOutput {

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "execution_id", length = 32)
	private String executionId;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "node_id", length = 64)
	private String nodeId;

	@Column(name = "node_name", length = 128)
	private String nodeName;

	@Column(name = "row_index")
	private Integer rowIndex;

	@Lob
	@Column(name = "data_json")
	private String dataJson;

	/** 写入幂等键（executionId:rowIndex，与数据 itemKey/去重键分离），唯一索引防重复落库 */
	@Column(name = "idempotency_key", length = 96)
	private String idempotencyKey;

	@Column(name = "create_date")
	private Date createDate;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getExecutionId() { return executionId; }
	public void setExecutionId(String executionId) { this.executionId = executionId; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getNodeId() { return nodeId; }
	public void setNodeId(String nodeId) { this.nodeId = nodeId; }
	public String getNodeName() { return nodeName; }
	public void setNodeName(String nodeName) { this.nodeName = nodeName; }
	public Integer getRowIndex() { return rowIndex; }
	public void setRowIndex(Integer rowIndex) { this.rowIndex = rowIndex; }
	public String getDataJson() { return dataJson; }
	public void setDataJson(String dataJson) { this.dataJson = dataJson; }
	public String getIdempotencyKey() { return idempotencyKey; }
	public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

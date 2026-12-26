package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * 流程执行历史记录：每次执行（定时/手动/REST/编辑器测试）落一行。
 * status: RUNNING / SUCCESS / FAILED
 * triggerType: SCHEDULED / MANUAL / REST / TEST
 */
@Entity
@Table(name = "sp_execution_record")
public class ExecutionRecord {

	public static final String STATUS_RUNNING = "RUNNING";
	public static final String STATUS_SUCCESS = "SUCCESS";
	public static final String STATUS_FAILED = "FAILED";
	public static final String STATUS_PARTIALLY_SUCCEEDED = "PARTIALLY_SUCCEEDED";

	public static final String TRIGGER_SCHEDULED = "SCHEDULED";
	public static final String TRIGGER_MANUAL = "MANUAL";
	public static final String TRIGGER_REST = "REST";
	public static final String TRIGGER_TEST = "TEST";
	public static final String TRIGGER_RESUME = "RESUME";

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "flow_id", length = 64)
	private String flowId;

	@Column(name = "flow_name", length = 128)
	private String flowName;

	@Column(name = "trigger_type", length = 16)
	private String triggerType;

	@Column(name = "status", length = 32)
	private String status;

	@Column(name = "start_time")
	private Date startTime;

	@Column(name = "end_time")
	private Date endTime;

	@Column(name = "duration_ms")
	private Long durationMs;

	@Column(name = "output_count")
	private Integer outputCount;

	@Lob
	@Column(name = "error_message")
	private String errorMessage;

	/** 输出数据质量报告 JSON（DataQualityService 计算）：rowCount/fieldCount/duplicateRate/fields[...] */
	@Lob
	@Column(name = "quality_json")
	private String qualityJson;

	/** 失败归因分类（FailureClassifier），成功时为空 */
	@Column(name = "failure_category", length = 32)
	private String failureCategory;

	/** 失败页面快照（resp HTML 截断），无响应时为空 */
	@Lob
	@Column(name = "snapshot_html")
	private String snapshotHtml;

	/** 节点耗时瀑布 JSON：[{nodeId,nodeName,durationMs,status}]（上限500条） */
	@Lob
	@Column(name = "node_timings_json")
	private String nodeTimingsJson;

	@Column(name = "create_date")
	private Date createDate;

	/** 是否有可续跑 checkpoint（列表查询时填充，不落库） */
	@Transient
	private boolean hasCheckpoint;

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getFlowId() { return flowId; }
	public void setFlowId(String flowId) { this.flowId = flowId; }
	public String getFlowName() { return flowName; }
	public void setFlowName(String flowName) { this.flowName = flowName; }
	public String getTriggerType() { return triggerType; }
	public void setTriggerType(String triggerType) { this.triggerType = triggerType; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
	public Date getStartTime() { return startTime; }
	public void setStartTime(Date startTime) { this.startTime = startTime; }
	public Date getEndTime() { return endTime; }
	public void setEndTime(Date endTime) { this.endTime = endTime; }
	public Long getDurationMs() { return durationMs; }
	public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
	public Integer getOutputCount() { return outputCount; }
	public void setOutputCount(Integer outputCount) { this.outputCount = outputCount; }
	public String getErrorMessage() { return errorMessage; }
	public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
	public String getQualityJson() { return qualityJson; }
	public void setQualityJson(String qualityJson) { this.qualityJson = qualityJson; }
	public String getFailureCategory() { return failureCategory; }
	public void setFailureCategory(String failureCategory) { this.failureCategory = failureCategory; }
	public String getSnapshotHtml() { return snapshotHtml; }
	public void setSnapshotHtml(String snapshotHtml) { this.snapshotHtml = snapshotHtml; }
	public boolean isHasCheckpoint() { return hasCheckpoint; }
	public void setHasCheckpoint(boolean hasCheckpoint) { this.hasCheckpoint = hasCheckpoint; }
	public String getNodeTimingsJson() { return nodeTimingsJson; }
	public void setNodeTimingsJson(String nodeTimingsJson) { this.nodeTimingsJson = nodeTimingsJson; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

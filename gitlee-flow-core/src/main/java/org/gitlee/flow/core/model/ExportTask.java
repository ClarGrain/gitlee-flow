package org.gitlee.flow.core.model;
import java.util.Date;
import jakarta.persistence.*;
/** 异步导出任务：生成 CSV/JSON/JSONL 内容落库，签名链接过期下载 */
@Entity @Table(name = "sp_export_task")
public class ExportTask {
	public static final String PENDING = "PENDING", RUNNING = "RUNNING", DONE = "DONE", FAILED = "FAILED";
	@Id @Column(name = "id", length = 32) private String id;
	@Column(name = "execution_id", length = 32) private String executionId;
	@Column(name = "flow_id", length = 64) private String flowId;
	@Column(name = "format", length = 16) private String format;
	@Column(name = "status", length = 16) private String status;
	@Lob @Column(name = "content") private String content;
	@Column(name = "row_count") private Integer rowCount;
	@Column(name = "error_message", length = 512) private String errorMessage;
	@Column(name = "expires_at") private Date expiresAt;
	@Column(name = "create_date") private Date createDate;
	@Column(name = "update_date") private Date updateDate;
	public String getId() { return id; } public void setId(String v) { id = v; }
	public String getExecutionId() { return executionId; } public void setExecutionId(String v) { executionId = v; }
	public String getFlowId() { return flowId; } public void setFlowId(String v) { flowId = v; }
	public String getFormat() { return format; } public void setFormat(String v) { format = v; }
	public String getStatus() { return status; } public void setStatus(String v) { status = v; }
	public String getContent() { return content; } public void setContent(String v) { content = v; }
	public Integer getRowCount() { return rowCount; } public void setRowCount(Integer v) { rowCount = v; }
	public String getErrorMessage() { return errorMessage; } public void setErrorMessage(String v) { errorMessage = v; }
	public Date getExpiresAt() { return expiresAt; } public void setExpiresAt(Date v) { expiresAt = v; }
	public Date getCreateDate() { return createDate; } public void setCreateDate(Date v) { createDate = v; }
	public Date getUpdateDate() { return updateDate; } public void setUpdateDate(Date v) { updateDate = v; }
}

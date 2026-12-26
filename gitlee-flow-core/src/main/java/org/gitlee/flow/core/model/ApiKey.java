package org.gitlee.flow.core.model;
import java.util.Date;
import jakarta.persistence.*;
/** 只读 API Key（数据出口）：只存 SHA-256 哈希，可禁用/轮换，带每分钟限速 */
@Entity @Table(name = "sp_api_key")
public class ApiKey {
	@Id @Column(name = "id", length = 32) private String id;
	@Column(name = "name", length = 128) private String name;
	@Column(name = "key_hash", length = 64) private String keyHash;
	@Column(name = "enabled", length = 1) private String enabled = "1";
	@Column(name = "rate_limit_per_min") private Integer rateLimitPerMin = 60;
	@Column(name = "create_date") private Date createDate;
	@Column(name = "last_used_date") private Date lastUsedDate;
	public String getId() { return id; } public void setId(String v) { id = v; }
	public String getName() { return name; } public void setName(String v) { name = v; }
	public String getKeyHash() { return keyHash; } public void setKeyHash(String v) { keyHash = v; }
	public String getEnabled() { return enabled; } public void setEnabled(String v) { enabled = v; }
	public Integer getRateLimitPerMin() { return rateLimitPerMin; } public void setRateLimitPerMin(Integer v) { rateLimitPerMin = v; }
	public Date getCreateDate() { return createDate; } public void setCreateDate(Date v) { createDate = v; }
	public Date getLastUsedDate() { return lastUsedDate; } public void setLastUsedDate(Date v) { lastUsedDate = v; }
}

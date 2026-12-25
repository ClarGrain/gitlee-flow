package org.gitlee.flow.core.model;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 全局代理池条目（sp_proxy）。enabled='1' 的条目参与全局轮换。
 * protocol: http / https / socks5（https 按 http 代理隧道处理）。
 */
@Entity
@Table(name = "sp_proxy")
public class ProxyConfig {

	@Id
	@Column(name = "id", length = 32)
	private String id;

	@Column(name = "host", length = 255)
	private String host;

	@Column(name = "port")
	private Integer port;

	@Column(name = "protocol", length = 16)
	private String protocol = "http";

	@Column(name = "username", length = 128)
	private String username;

	/** 入参可写、出参不回显，避免接口泄露代理密码 */
	@Column(name = "password", length = 255)
	@JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
	private String password;

	@Column(name = "enabled", length = 1)
	private String enabled = "1";

	@Column(name = "remark", length = 255)
	private String remark;

	@Column(name = "create_date")
	private Date createDate;

	/** 形如 http://user:***@host:port 的脱敏展示串 */
	@Transient
	public String getDisplay() {
		StringBuilder sb = new StringBuilder();
		sb.append(protocol == null ? "http" : protocol).append("://");
		if (username != null && !username.isBlank()) {
			sb.append(username).append(":***@");
		}
		sb.append(host).append(":").append(port);
		return sb.toString();
	}

	public String getId() { return id; }
	public void setId(String id) { this.id = id; }
	public String getHost() { return host; }
	public void setHost(String host) { this.host = host; }
	public Integer getPort() { return port; }
	public void setPort(Integer port) { this.port = port; }
	public String getProtocol() { return protocol; }
	public void setProtocol(String protocol) { this.protocol = protocol; }
	public String getUsername() { return username; }
	public void setUsername(String username) { this.username = username; }
	public String getPassword() { return password; }
	public void setPassword(String password) { this.password = password; }
	public String getEnabled() { return enabled; }
	public void setEnabled(String enabled) { this.enabled = enabled; }
	public String getRemark() { return remark; }
	public void setRemark(String remark) { this.remark = remark; }
	public Date getCreateDate() { return createDate; }
	public void setCreateDate(Date createDate) { this.createDate = createDate; }
}

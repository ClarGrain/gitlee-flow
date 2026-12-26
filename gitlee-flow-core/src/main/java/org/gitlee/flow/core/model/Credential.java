package org.gitlee.flow.core.model;
import java.util.Date;
import jakarta.persistence.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
/** 登录态凭据（sp_credential）：secret_cipher 为 AES-GCM 密文，接口永不回显明文/密文。type: cookie|session|header */
@Entity @Table(name="sp_credential")
public class Credential {
    @Id @Column(name="id",length=32) private String id;
    @Column(name="name",length=128) private String name;
    @Column(name="type",length=16) private String type="cookie";
    @Column(name="domain",length=255) private String domain;
    @JsonIgnore @Column(name="secret_cipher",columnDefinition="longtext") private String secretCipher;
    @Column(name="expires_at") private Date expiresAt;
    @Column(name="enabled",length=1) private String enabled="1";
    @Column(name="remark",length=512) private String remark;
    @Column(name="probe_url",length=512) private String probeUrl;
    @Column(name="probe_keyword",length=255) private String probeKeyword;
    @Column(name="last_probe_at") private Date lastProbeAt;
    @Column(name="last_probe_status",length=16) private String lastProbeStatus;
    /** 连续探活失败次数（dead 计数，alive 清零，unknown 不计）；达阈值才熔断拦截 */
    @Column(name="probe_fail_count") private Integer probeFailCount;
    /** 绑定确认：允许引用本凭据的流程名（逗号分隔，root flowName）；* = 显式共享全部；空 = 未绑定（旧数据/共享，见 require-binding） */
    @Column(name="allowed_flows",length=1024) private String allowedFlows;
    @Column(name="create_date") private Date createDate;
    @Column(name="update_date") private Date updateDate;
    public String getId(){return id;} public void setId(String v){id=v;}
    public String getName(){return name;} public void setName(String v){name=v;}
    public String getType(){return type;} public void setType(String v){type=v;}
    public String getDomain(){return domain;} public void setDomain(String v){domain=v;}
    @JsonIgnore public String getSecretCipher(){return secretCipher;} public void setSecretCipher(String v){secretCipher=v;}
    public Date getExpiresAt(){return expiresAt;} public void setExpiresAt(Date v){expiresAt=v;}
    public String getEnabled(){return enabled;} public void setEnabled(String v){enabled=v;}
    public String getRemark(){return remark;} public void setRemark(String v){remark=v;}
    public String getProbeUrl(){return probeUrl;} public void setProbeUrl(String v){probeUrl=v;}
    public String getProbeKeyword(){return probeKeyword;} public void setProbeKeyword(String v){probeKeyword=v;}
    public Date getLastProbeAt(){return lastProbeAt;} public void setLastProbeAt(Date v){lastProbeAt=v;}
    public String getLastProbeStatus(){return lastProbeStatus;} public void setLastProbeStatus(String v){lastProbeStatus=v;}
    public Integer getProbeFailCount(){return probeFailCount;} public void setProbeFailCount(Integer v){probeFailCount=v;}
    public String getAllowedFlows(){return allowedFlows;} public void setAllowedFlows(String v){allowedFlows=v;}
    public Date getCreateDate(){return createDate;} public void setCreateDate(Date v){createDate=v;}
    public Date getUpdateDate(){return updateDate;} public void setUpdateDate(Date v){updateDate=v;}
}

package org.gitlee.flow.core.model;
import java.util.Date;
import jakarta.persistence.*;
/** 按域名限速（sp_domain_rate）：qps 与 intervalMs 取更严格者（间隔更大者）。domain 支持 *.example.com 通配。 */
@Entity @Table(name="sp_domain_rate")
public class DomainRateLimit {
    @Id @Column(name="id",length=32) private String id;
    @Column(name="domain",length=255) private String domain;
    @Column(name="qps") private Double qps;
    @Column(name="interval_ms") private Long intervalMs;
    @Column(name="enabled",length=1) private String enabled="1";
    @Column(name="remark",length=512) private String remark;
    @Column(name="create_date") private Date createDate;
    @Column(name="update_date") private Date updateDate;
    public String getId(){return id;} public void setId(String v){id=v;}
    public String getDomain(){return domain;} public void setDomain(String v){domain=v;}
    public Double getQps(){return qps;} public void setQps(Double v){qps=v;}
    public Long getIntervalMs(){return intervalMs;} public void setIntervalMs(Long v){intervalMs=v;}
    public String getEnabled(){return enabled;} public void setEnabled(String v){enabled=v;}
    public String getRemark(){return remark;} public void setRemark(String v){remark=v;}
    public Date getCreateDate(){return createDate;} public void setCreateDate(Date v){createDate=v;}
    public Date getUpdateDate(){return updateDate;} public void setUpdateDate(Date v){updateDate=v;}
    /** 生效间隔 ms：max(intervalMs, 1000/qps)，无配置返回 0 */
    public long effectiveIntervalMs(){
        long ms=intervalMs==null?0:Math.max(0,intervalMs);
        if(qps!=null&&qps>0) ms=Math.max(ms,(long)Math.ceil(1000.0/qps));
        return ms;
    }
}

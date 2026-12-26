package org.gitlee.flow.core.service;
import java.text.SimpleDateFormat;
import java.util.*;
import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.Credential;
import org.gitlee.flow.core.repository.CredentialRepository;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
/**
 * 登录态凭据库：Cookie/Session/Header 加密存储（AES-GCM，密钥见 CredentialCrypto），
 * 列表脱敏、过期状态（ok/expiring≤提醒天数/expired/none）、到期写入告警中心（sp_alert_record，去重）。
 * 节点引用：credential 属性填凭据 id 或名称（root 全局同名属性为默认值）。
 */
@Service
public class CredentialService {
    private static final Logger log=LoggerFactory.getLogger(CredentialService.class);
    private final CredentialRepository repo; private final CredentialCrypto crypto;
    private final JdbcTemplate jdbc;
    @Value("${gitlee.credential.expiry-warn-days:7}") private int warnDays;
    public CredentialService(CredentialRepository repo,CredentialCrypto crypto,JdbcTemplate jdbc){
        this.repo=repo; this.crypto=crypto; this.jdbc=jdbc;
    }
    public boolean keyConfigured(){return crypto.isKeyConfigured();}
    public int warnDays(){return warnDays;}

    public List<Map<String,Object>> listMasked(){
        List<Map<String,Object>> out=new ArrayList<>();
        for(Credential c:repo.findAllByOrderByCreateDateAsc()) out.add(masked(c));
        return out;
    }
    public Map<String,Object> masked(Credential c){
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("id",c.getId()); m.put("name",c.getName()); m.put("type",c.getType());
        m.put("domain",c.getDomain()); m.put("enabled",c.getEnabled()); m.put("remark",c.getRemark());
        m.put("expiresAt",fmt(c.getExpiresAt())); m.put("createDate",fmt(c.getCreateDate())); m.put("updateDate",fmt(c.getUpdateDate()));
        String plain=null; try{plain=crypto.decrypt(c.getSecretCipher());}catch(Exception e){m.put("decryptError",e.getMessage());}
        m.put("masked",CredentialCrypto.mask(plain));
        m.put("probeUrl",c.getProbeUrl()); m.put("probeKeyword",c.getProbeKeyword());
        m.put("lastProbeAt",fmt(c.getLastProbeAt())); m.put("lastProbeStatus",c.getLastProbeStatus());
        m.put("expiryStatus",expiryStatus(c.getExpiresAt(),warnDays));
        m.put("daysLeft",daysLeft(c.getExpiresAt()));
        return m;
    }
    static String fmt(Date d){return d==null?null:new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(d);}
    public static String expiryStatus(Date expiresAt,int warnDays){
        if(expiresAt==null) return "none";
        long now=System.currentTimeMillis();
        if(expiresAt.getTime()<=now) return "expired";
        if(expiresAt.getTime()-now<=warnDays*86400000L) return "expiring";
        return "ok";
    }
    public static Long daysLeft(Date expiresAt){
        if(expiresAt==null) return null;
        return Math.floorDiv(expiresAt.getTime()-System.currentTimeMillis(),86400000L);
    }
    @Transactional
    public Map<String,Object> save(String id,String name,String type,String domain,String secret,Date expiresAt,String enabled,String remark){
        return save(id,name,type,domain,secret,expiresAt,enabled,remark,null,null);
    }
    @Transactional
    public Map<String,Object> save(String id,String name,String type,String domain,String secret,Date expiresAt,String enabled,String remark,String probeUrl,String probeKeyword){
        if(StringUtils.isBlank(name)) throw new IllegalArgumentException("凭据名称不能为空");
        String t=StringUtils.defaultIfBlank(type,"cookie").trim().toLowerCase();
        if(!List.of("cookie","session","header").contains(t)) throw new IllegalArgumentException("type 只支持 cookie/session/header");
        Credential c;
        if(StringUtils.isBlank(id)){
            if(StringUtils.isBlank(secret)) throw new IllegalArgumentException("新建凭据必须填写内容（Cookie/Session/Header）");
            if(repo.findByName(name.trim()).isPresent()) throw new IllegalArgumentException("凭据名称已存在: "+name.trim());
            c=new Credential(); c.setId(UUID.randomUUID().toString().replace("-","")); c.setCreateDate(new Date());
        }else{
            c=repo.findById(id).orElseThrow(()->new IllegalArgumentException("凭据不存在: "+id));
            repo.findByName(name.trim()).filter(o->!o.getId().equals(id))
                .ifPresent(o->{throw new IllegalArgumentException("凭据名称已存在: "+name.trim());});
        }
        c.setName(name.trim()); c.setType(t); c.setDomain(StringUtils.trimToNull(domain));
        if(StringUtils.isNotBlank(secret)) c.setSecretCipher(crypto.encrypt(secret.trim()));
        c.setExpiresAt(expiresAt);
        c.setEnabled("0".equals(enabled)?"0":"1");
        c.setRemark(remark); c.setProbeUrl(StringUtils.trimToNull(probeUrl)); c.setProbeKeyword(StringUtils.trimToNull(probeKeyword));
        c.setUpdateDate(new Date());
        return masked(repo.save(c));
    }
    @Transactional public void remove(String id){repo.deleteById(id);}
    @Transactional public Map<String,Object> setEnabled(String id,boolean en){
        Credential c=repo.findById(id).orElseThrow(()->new IllegalArgumentException("凭据不存在: "+id));
        c.setEnabled(en?"1":"0"); c.setUpdateDate(new Date()); return masked(repo.save(c));
    }
    /** 按 id 或名称解析为请求头。禁用/过期直接抛错，避免拿失效登录态静默抓取。 */
    public Map<String,String> resolveHeaders(String ref){
        if(StringUtils.isBlank(ref)) return Map.of();
        String r=ref.trim();
        Credential c=repo.findById(r).orElseGet(()->repo.findByName(r)
            .orElseThrow(()->new IllegalArgumentException("凭据不存在（id/名称）: "+r)));
        if(!"1".equals(c.getEnabled())) throw new IllegalStateException("凭据已禁用: "+c.getName());
        if("dead".equals(c.getLastProbeStatus()))
            throw new IllegalStateException("凭据探活失败（登录态疑似失效）: "+c.getName()+"，请更新后重新探活再运行");
        if("expired".equals(expiryStatus(c.getExpiresAt(),warnDays)))
            throw new IllegalStateException("凭据已过期: "+c.getName()+"（过期时间 "+fmt(c.getExpiresAt())+"），请更新登录态");
        String plain=crypto.decrypt(c.getSecretCipher());
        return toHeaders(c.getType(),plain);
    }
    /** 纯函数：凭据内容 -> 请求头。cookie/session -> Cookie 头；header -> 逐行 Name: value 或 JSON 对象。 */
    public static Map<String,String> toHeaders(String type,String plain){
        Map<String,String> h=new LinkedHashMap<>();
        if(StringUtils.isBlank(plain)) return h;
        String v=plain.trim();
        if("header".equals(type)){
            if(v.startsWith("{")){
                try{
                    com.alibaba.fastjson2.JSONObject o=com.alibaba.fastjson2.JSON.parseObject(v);
                    o.forEach((k,val)->{if(val!=null)h.put(k,String.valueOf(val));});
                    return h;
                }catch(Exception ignore){/* 落到逐行解析 */}
            }
            for(String line:v.split("\\r?\\n")){
                int i=line.indexOf(':');
                if(i>0) h.put(line.substring(0,i).trim(),line.substring(i+1).trim());
            }
            return h;
        }
        // cookie / session
        if(v.toLowerCase().startsWith("cookie:")) v=v.substring(7).trim();
        if(!v.contains("=")) v="session="+v;
        h.put("Cookie",v);
        return h;
    }
    /** 到期汇总（仪表盘/管理页提醒）：expired/expiring 计数 + 明细；同时落告警中心（去重）。 */
    public Map<String,Object> expirySummary(){
        List<Map<String,Object>> items=new ArrayList<>(); int expired=0,expiring=0;
        for(Credential c:repo.findAllByOrderByCreateDateAsc()){
            if(!"1".equals(c.getEnabled())) continue;
            String st=expiryStatus(c.getExpiresAt(),warnDays);
            if("expired".equals(st)) expired++; else if("expiring".equals(st)) expiring++; else continue;
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("id",c.getId()); m.put("name",c.getName()); m.put("domain",c.getDomain());
            m.put("expiresAt",fmt(c.getExpiresAt())); m.put("expiryStatus",st); m.put("daysLeft",daysLeft(c.getExpiresAt()));
            items.add(m);
            ensureAlert(c,st);
        }
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("expiredCount",expired); out.put("expiringCount",expiring);
        out.put("warnDays",warnDays); out.put("keyConfigured",keyConfigured()); out.put("items",items);
        return out;
    }
    /** 写入 sp_alert_record（rule_id=credential-expiry）；同消息已有 OPEN 记录则不重复。表不存在时静默跳过。 */
    void ensureAlert(Credential c,String status){
        try{
            String msg="expired".equals(status)
                ? "登录凭据已过期: "+c.getName()+"（"+fmt(c.getExpiresAt())+"）"
                : "登录凭据即将过期: "+c.getName()+"（"+fmt(c.getExpiresAt())+"，剩余 "+daysLeft(c.getExpiresAt())+" 天）";
            Integer n=jdbc.queryForObject(
                "select count(*) from sp_alert_record where rule_id='credential-expiry' and status='OPEN' and message=?",
                Integer.class,msg);
            if(n!=null&&n>0) return;
            jdbc.update("insert into sp_alert_record (id,rule_id,rule_name,flow_id,flow_name,level,message,status,notified,create_date) values (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString().replace("-",""),"credential-expiry","凭据到期提醒",null,null,
                "expired".equals(status)?"CRITICAL":"WARN",msg,"OPEN","0",new Date());
        }catch(Exception e){ log.debug("凭据到期告警落库跳过: {}",e.getMessage()); }
    }

    /**
     * 主动探活（第二层）：带凭据请求 probeUrl；probeKeyword 非空时页面须包含该词才算活，
     * 否则用被动 auth 判定。结果落 last_probe_status=alive/dead/unknown。
     */
    @Transactional
    public Map<String,Object> probe(String id){
        Credential c=repo.findById(id).orElseThrow(()->new IllegalArgumentException("凭据不存在: "+id));
        if(StringUtils.isBlank(c.getProbeUrl())) throw new IllegalArgumentException("未配置探活 URL（probeUrl）");
        String status; String detail;
        try{
            org.jsoup.Connection conn=org.jsoup.Jsoup.connect(c.getProbeUrl()).timeout(10000)
                .ignoreContentType(true).ignoreHttpErrors(true).followRedirects(true)
                .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36");
            toHeaders(c.getType(),crypto.decrypt(c.getSecretCipher())).forEach(conn::header);
            org.jsoup.Connection.Response r=conn.execute();
            String body=r.body()==null?"":r.body();
            if(StringUtils.isNotBlank(c.getProbeKeyword())){
                boolean hit=body.contains(c.getProbeKeyword());
                status=hit?"alive":"dead";
                detail=hit?"探活页包含关键词「"+c.getProbeKeyword()+"」":"探活页未包含关键词「"+c.getProbeKeyword()+"」（HTTP "+r.statusCode()+"）";
            }else{
                String reason=detectAuthFailure(r.statusCode(),body,r.url().toString());
                status=reason==null?"alive":"dead";
                detail=reason==null?"探活正常（HTTP "+r.statusCode()+"）":reason;
            }
        }catch(Exception e){ status="unknown"; detail="探活请求失败: "+e.getMessage(); }
        c.setLastProbeAt(new Date()); c.setLastProbeStatus(status); repo.save(c);
        if("dead".equals(status)) recordAuthAlert(c.getName(),"登录凭据探活失败: "+c.getName()+"（"+detail+"）","CRITICAL");
        Map<String,Object> m=masked(c); m.put("probeDetail",detail); return m;
    }
    /**
     * 被动 auth 判定（第一层，纯函数）：401、跳转登录页、登录表单/请登录文案判为失效，返回原因；正常返回 null。
     * 403 单独不判死（可能是 WAF/权限），403+登录文案才判。
     */
    public static String detectAuthFailure(int status,String body,String finalUrl){
        if(status==401) return "HTTP 401 未授权，登录态疑似失效";
        String url=finalUrl==null?"":finalUrl.toLowerCase();
        if(url.contains("/login")||url.contains("signin")||url.contains("passport"))
            return "被重定向到登录页: "+finalUrl;
        String b=body==null?"":body;
        String low=b.toLowerCase();
        boolean loginForm=low.contains("type=\"password\"")||low.contains("type='password'");
        boolean loginText=b.contains("请登录")||b.contains("请先登录")||b.contains("登录已过期")
            ||b.contains("登录失效")||low.contains("please log in")||low.contains("login required")
            ||low.contains("session expired");
        if(loginText) return "页面出现登录失效文案";
        if(loginForm&&(status==403||b.length()<20000)) return "页面为登录表单（疑似被踢回登录页）";
        return null;
    }
    /** 被动检测命中：停流程前落告警中心（去重）。 */
    public void recordAuthAlert(String credentialName,String message,String level){
        try{
            Integer n=jdbc.queryForObject(
                "select count(*) from sp_alert_record where rule_id='credential-auth' and status='OPEN' and message=?",
                Integer.class,message);
            if(n!=null&&n>0) return;
            jdbc.update("insert into sp_alert_record (id,rule_id,rule_name,flow_id,flow_name,level,message,status,notified,create_date) values (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString().replace("-",""),"credential-auth","登录态失效",null,null,
                level==null?"CRITICAL":level,message,"OPEN","0",new Date());
        }catch(Exception e){ log.debug("登录态告警落库跳过: {}",e.getMessage()); }
    }
}

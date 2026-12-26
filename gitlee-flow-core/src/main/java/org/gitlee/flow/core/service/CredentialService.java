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
 * 绑定确认：allowedFlows 非空时只有名单内流程（root flowName）可引用，* 为显式共享；
 * 凭据 domain 非空时目标 host 必须是该域或其子域，防止把登录态发往任意站点。
 * 探活熔断：连续 dead 达阈值（默认 3）才拦截，冷却期（默认 30 分钟）后自动放行半开恢复。
 */
@Service
public class CredentialService {
    private static final Logger log=LoggerFactory.getLogger(CredentialService.class);
    private final CredentialRepository repo; private final CredentialCrypto crypto;
    private final JdbcTemplate jdbc;
    @Value("${gitlee.credential.expiry-warn-days:7}") private int warnDays;
    /** 探活连续失败熔断阈值（单次失败不拦截，防误报） */
    @Value("${gitlee.credential.probe-fail-threshold:3}") private int probeFailThreshold;
    /** 熔断冷却分钟数：期满后自动放行（半开），探活成功清零计数 */
    @Value("${gitlee.credential.probe-block-minutes:30}") private int probeBlockMinutes;
    /** true 时未绑定 allowedFlows 的凭据一律拒绝引用（严格模式；默认 false 兼容旧共享凭据） */
    @Value("${gitlee.credential.require-binding:false}") private boolean requireBinding;
    public CredentialService(CredentialRepository repo,CredentialCrypto crypto,JdbcTemplate jdbc){
        this.repo=repo; this.crypto=crypto; this.jdbc=jdbc;
    }
    public boolean keyConfigured(){return crypto.isKeyConfigured();}
    public boolean keyDevMode(){return crypto.isDevKey();}
    public int probeFailThreshold(){return Math.max(1,probeFailThreshold);}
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
        m.put("probeFailCount",c.getProbeFailCount()==null?0:c.getProbeFailCount());
        m.put("probeFailThreshold",probeFailThreshold());
        m.put("probeBlocked",probeBlocked(c.getProbeFailCount(),c.getLastProbeAt(),probeFailThreshold(),probeBlockMinutes*60000L,System.currentTimeMillis()));
        m.put("allowedFlows",c.getAllowedFlows());
        m.put("keyCurrent",crypto.isCurrentKey(c.getSecretCipher()));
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
        return save(id,name,type,domain,secret,expiresAt,enabled,remark,probeUrl,probeKeyword,null);
    }
    /** allowedFlows=null 表示不修改已有绑定；空串表示清空绑定（回到未绑定/共享） */
    @Transactional
    public Map<String,Object> save(String id,String name,String type,String domain,String secret,Date expiresAt,String enabled,String remark,String probeUrl,String probeKeyword,String allowedFlows){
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
        if(allowedFlows!=null) c.setAllowedFlows(normalizeAllowedFlows(allowedFlows));
        if(StringUtils.isNotBlank(secret)) c.setSecretCipher(crypto.encrypt(secret.trim()));
        else reencryptIfStale(c); // 编辑保存时顺带把旧密钥密文迁移到当前密钥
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
    /** 按 id 或名称解析为请求头（无流程/目标上下文的旧调用：已绑定凭据会被拒绝，须走带上下文重载）。 */
    public Map<String,String> resolveHeaders(String ref){ return resolveHeaders(ref,null,null); }
    /**
     * 按 id 或名称解析为请求头，并做绑定确认：凭据必须存在、启用、未过期、未熔断；
     * allowedFlows 非空时 flowName 必须在名单内（* 除外）；domain 非空且 targetUrl 已知时
     * 目标 host 必须是该域或其子域。任一不满足直接抛错，绝不把登录态发给未确认的流程/站点。
     */
    public Map<String,String> resolveHeaders(String ref,String flowName,String targetUrl){
        if(StringUtils.isBlank(ref)) return Map.of();
        String r=ref.trim();
        Credential c=repo.findById(r).orElseGet(()->repo.findByName(r)
            .orElseThrow(()->new IllegalArgumentException("凭据不存在（id/名称）: "+r)));
        if(!"1".equals(c.getEnabled())) throw new IllegalStateException("凭据已禁用: "+c.getName());
        if(!bindingAllowed(c.getAllowedFlows(),flowName,requireBinding))
            throw new IllegalStateException("凭据未绑定确认: 流程「"+StringUtils.defaultIfBlank(flowName,"(未知)")
                +"」不在凭据「"+c.getName()+"」的允许引用名单内，请在凭据库确认绑定后再运行");
        String host=DomainRateLimitService.hostOf(targetUrl);
        if(host!=null&&!domainAllowed(c.getDomain(),host))
            throw new IllegalStateException("凭据域名绑定不符: 凭据「"+c.getName()+"」适用于 "+c.getDomain()
                +"，拒绝把登录态发往 "+host);
        if(probeBlocked(c.getProbeFailCount(),c.getLastProbeAt(),probeFailThreshold(),probeBlockMinutes*60000L,System.currentTimeMillis()))
            throw new IllegalStateException("凭据探活连续失败 "+c.getProbeFailCount()+" 次已熔断（登录态疑似失效）: "+c.getName()
                +"，请更新后重新探活，或等待冷却 "+probeBlockMinutes+" 分钟后自动恢复");
        if("expired".equals(expiryStatus(c.getExpiresAt(),warnDays)))
            throw new IllegalStateException("凭据已过期: "+c.getName()+"（过期时间 "+fmt(c.getExpiresAt())+"），请更新登录态");
        String plain=crypto.decrypt(c.getSecretCipher());
        if(reencryptIfStale(c,plain)){ try{ repo.save(c); }catch(Exception e){ log.debug("凭据密钥轮换迁移落库跳过: {}",e.getMessage()); } }
        return toHeaders(c.getType(),plain);
    }
    /** 绑定确认纯函数：名单空=未绑定（严格模式拒绝，否则兼容放行）；* =显式共享；否则 flowName 须在名单内（忽略大小写）。 */
    public static boolean bindingAllowed(String allowedFlows,String flowName,boolean requireBinding){
        List<String> list=parseAllowedFlows(allowedFlows);
        if(list.isEmpty()) return !requireBinding;
        if(list.contains("*")) return true;
        if(StringUtils.isBlank(flowName)) return false;
        for(String f:list) if(f.equalsIgnoreCase(flowName.trim())) return true;
        return false;
    }
    public static List<String> parseAllowedFlows(String allowedFlows){
        List<String> out=new ArrayList<>();
        if(StringUtils.isBlank(allowedFlows)) return out;
        for(String f:allowedFlows.split("[,，;；\n]")){ String t=f.trim(); if(!t.isEmpty()) out.add(t); }
        return out;
    }
    static String normalizeAllowedFlows(String allowedFlows){
        List<String> list=parseAllowedFlows(allowedFlows);
        return list.isEmpty()?null:String.join(",",list);
    }
    /** 域名绑定纯函数：domain 空=不限；否则 host 须等于 domain 或为其子域（domain 可带 *. 前缀）。 */
    public static boolean domainAllowed(String domain,String host){
        if(StringUtils.isBlank(domain)) return true;
        if(StringUtils.isBlank(host)) return false;
        String d=domain.trim().toLowerCase();
        if(d.startsWith("*.")) d=d.substring(2);
        String h=host.trim().toLowerCase();
        return h.equals(d)||h.endsWith("."+d);
    }
    /** 探活熔断纯函数：连续失败达阈值且仍在冷却期内才拦截；冷却期满自动放行（半开恢复）。 */
    public static boolean probeBlocked(Integer failCount,Date lastProbeAt,int threshold,long cooldownMs,long now){
        if(failCount==null||failCount<Math.max(1,threshold)) return false;
        if(lastProbeAt==null||cooldownMs<=0) return true;
        return now-lastProbeAt.getTime()<cooldownMs;
    }
    /** 连续失败计数纯函数：alive 清零，dead +1，unknown（网络等误报源）不计数也不清零。 */
    public static int nextFailCount(Integer prev,String status){
        int p=prev==null?0:prev;
        if("alive".equals(status)) return 0;
        if("dead".equals(status)) return p+1;
        return p;
    }
    /** 旧密钥密文迁移到当前密钥（轮换）；返回是否已重加密。解密失败/无当前密钥时静默跳过。 */
    boolean reencryptIfStale(Credential c){ 
        try{ return reencryptIfStale(c,crypto.decrypt(c.getSecretCipher())); }catch(Exception e){ return false; }
    }
    boolean reencryptIfStale(Credential c,String plain){
        if(plain==null||crypto.isCurrentKey(c.getSecretCipher())||!crypto.isKeyConfigured()&&!crypto.isDevKey()) return false;
        try{ c.setSecretCipher(crypto.encrypt(plain)); return true; }catch(Exception e){ return false; }
    }
    /** 全量密钥轮换迁移：把所有可解凭据重加密为当前密钥。返回 {migrated,alreadyCurrent,failed:[名称]}。 */
    @Transactional
    public Map<String,Object> rotateAllKeys(){
        int migrated=0,already=0; List<String> failed=new ArrayList<>();
        for(Credential c:repo.findAllByOrderByCreateDateAsc()){
            if(crypto.isCurrentKey(c.getSecretCipher())){ already++; continue; }
            if(reencryptIfStale(c)){ repo.save(c); migrated++; }
            else failed.add(c.getName());
        }
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("migrated",migrated); out.put("alreadyCurrent",already); out.put("failed",failed);
        return out;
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
        int failCount=nextFailCount(c.getProbeFailCount(),status);
        c.setLastProbeAt(new Date()); c.setLastProbeStatus(status); c.setProbeFailCount(failCount); repo.save(c);
        boolean circuitOpen="dead".equals(status)&&failCount>=probeFailThreshold();
        if(circuitOpen) recordAuthAlert(c.getName(),"登录凭据探活连续失败 "+failCount+" 次已熔断: "+c.getName()+"（"+detail+"）","CRITICAL");
        Map<String,Object> m=masked(c);
        m.put("probeDetail",detail+("dead".equals(status)
            ? "（连续失败 "+failCount+"/"+probeFailThreshold()+(circuitOpen?"，已熔断拦截，冷却 "+probeBlockMinutes+" 分钟后自动恢复":"，未达熔断阈值不拦截")+"）" : ""));
        return m;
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

package org.gitlee.flow.core.service;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.DomainRateLimit;
import org.gitlee.flow.core.repository.DomainRateLimitRepository;
import org.slf4j.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
/**
 * 按域名限速：配置存 sp_domain_rate（QPS/间隔取更严格者），请求前 acquire() 等待到允许时刻。
 * 匹配：精确域名优先，其次 *.example.com 通配（匹配子域，不含裸域）。节点可临时覆盖间隔（overrideMs>0 时取与配置的较大者）。
 * 进程内限速（多实例部署时各实例独立，属已知限制）。
 */
@Service
public class DomainRateLimitService {
    private static final Logger log=LoggerFactory.getLogger(DomainRateLimitService.class);
    private final DomainRateLimitRepository repo;
    private final Map<String,Long> lastAt=new ConcurrentHashMap<>();
    private final Map<String,Object> locks=new ConcurrentHashMap<>();
    private final Map<String,java.util.concurrent.Semaphore> semaphores=new ConcurrentHashMap<>();
    private final Map<String,Long> backoffUntil=new ConcurrentHashMap<>();
    private final Map<String,Long> penaltyInterval=new ConcurrentHashMap<>();
    /** 合规默认：无域名配置时默认 1 req/s（gitlee.rate.default-qps，0=不限；localhost 豁免） */
    @org.springframework.beans.factory.annotation.Value("${gitlee.rate.default-qps:1}") private double defaultQps;
    /** 合规默认：单域名并发上限 2 */
    @org.springframework.beans.factory.annotation.Value("${gitlee.rate.max-concurrency-per-domain:2}") private int maxConcurrency;
    public DomainRateLimitService(DomainRateLimitRepository repo){this.repo=repo;}

    public List<Map<String,Object>> list(){
        List<Map<String,Object>> out=new ArrayList<>();
        for(DomainRateLimit d:repo.findAllByOrderByCreateDateAsc()) out.add(view(d));
        return out;
    }
    static Map<String,Object> view(DomainRateLimit d){
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("id",d.getId()); m.put("domain",d.getDomain()); m.put("qps",d.getQps());
        m.put("intervalMs",d.getIntervalMs()); m.put("effectiveIntervalMs",d.effectiveIntervalMs());
        m.put("enabled",d.getEnabled()); m.put("remark",d.getRemark());
        return m;
    }
    @Transactional
    public Map<String,Object> save(String id,String domain,Double qps,Long intervalMs,String enabled,String remark){
        String dom=normalizeDomain(domain);
        if(dom==null) throw new IllegalArgumentException("域名不能为空（如 example.com 或 *.example.com）");
        if((qps==null||qps<=0)&&(intervalMs==null||intervalMs<=0))
            throw new IllegalArgumentException("QPS 与间隔(ms) 至少填一个正数");
        DomainRateLimit d;
        if(StringUtils.isBlank(id)){
            if(repo.findByDomainIgnoreCase(dom).isPresent()) throw new IllegalArgumentException("该域名已有配置: "+dom);
            d=new DomainRateLimit(); d.setId(UUID.randomUUID().toString().replace("-","")); d.setCreateDate(new Date());
        }else{
            d=repo.findById(id).orElseThrow(()->new IllegalArgumentException("限速配置不存在: "+id));
        }
        d.setDomain(dom); d.setQps(qps); d.setIntervalMs(intervalMs);
        d.setEnabled("0".equals(enabled)?"0":"1"); d.setRemark(remark); d.setUpdateDate(new Date());
        return view(repo.save(d));
    }
    @Transactional public void remove(String id){repo.deleteById(id);}
    public static String normalizeDomain(String domain){
        if(StringUtils.isBlank(domain)) return null;
        String d=domain.trim().toLowerCase();
        d=d.replaceFirst("^https?://",""); int slash=d.indexOf('/'); if(slash>=0)d=d.substring(0,slash);
        int colon=d.lastIndexOf(':'); if(colon>0&&!d.startsWith("*.")) d=d.substring(0,colon);
        return d.isEmpty()?null:d;
    }
    public static String hostOf(String url){
        if(StringUtils.isBlank(url)) return null;
        try{ String h=URI.create(url.trim()).getHost(); return h==null?null:h.toLowerCase(); }
        catch(Exception e){ return null; }
    }
    /** 域名是否命中配置（精确或 *. 通配） */
    public static boolean matches(String pattern,String host){
        if(pattern==null||host==null) return false;
        String p=pattern.toLowerCase(), h=host.toLowerCase();
        if(p.equals(h)) return true;
        return p.startsWith("*.")&&h.endsWith(p.substring(1))&&!h.equals(p.substring(2));
    }
    /** 当前域名生效间隔（无配置/DB 不可用返回 0，不阻断抓取） */
    public long intervalFor(String host){
        if(host==null) return 0;
        try{
            long best=0; boolean exact=false;
            for(DomainRateLimit d:repo.findByEnabledOrderByCreateDateAsc("1")){
                if(d.getDomain()!=null&&d.getDomain().equalsIgnoreCase(host)){ return d.effectiveIntervalMs(); }
                if(matches(d.getDomain(),host)) best=Math.max(best,d.effectiveIntervalMs());
            }
            if(best>0) return best;
            return defaultIntervalMs(host);
        }catch(Exception e){ log.debug("读取域名限速配置失败，用默认限速: {}",e.getMessage()); return defaultIntervalMs(host); }
    }
    /** 请求前等待；返回实际等待 ms。overrideMs 为节点级间隔（与配置取较大者）。 */
    public long acquire(String url,long overrideMs){
        String host=hostOf(url); if(host==null) return 0;
        long interval=Math.max(Math.max(intervalFor(host),Math.max(0,overrideMs)),
                penaltyInterval.getOrDefault(host,0L));
        long backoff=backoffUntil.getOrDefault(host,0L)-System.currentTimeMillis();
        if(backoff>0){
            try{ Thread.sleep(backoff); }catch(InterruptedException e){ Thread.currentThread().interrupt(); }
        }
        if(interval<=0) return Math.max(0,backoff);
        Object lock=locks.computeIfAbsent(host,k->new Object());
        synchronized(lock){
            long now=System.currentTimeMillis();
            long last=lastAt.getOrDefault(host,0L);
            long wait=last+interval-now;
            if(wait>0){
                try{ Thread.sleep(wait); }catch(InterruptedException e){ Thread.currentThread().interrupt(); }
            }
            long done=System.currentTimeMillis();
            lastAt.put(host,done);
            return Math.max(0,done-now);
        }
    }

    long defaultIntervalMs(String host){
        if(host==null||defaultQps<=0) return 0;
        if(host.equals("localhost")||host.equals("127.0.0.1")||host.equals("::1")) return 0;
        return (long)Math.ceil(1000.0/defaultQps);
    }
    public double getDefaultQps(){return defaultQps;}
    public int getMaxConcurrency(){return maxConcurrency;}
    /** 429 降速：记录退避截止与惩罚间隔（翻倍，上限 60s）；Retry-After 秒数优先。 */
    public void onTooManyRequests(String url,Long retryAfterSeconds){
        String host=hostOf(url); if(host==null) return;
        long backoffMs=retryAfterSeconds!=null&&retryAfterSeconds>0?retryAfterSeconds*1000L:60000L;
        backoffUntil.put(host,System.currentTimeMillis()+Math.min(backoffMs,600000L));
        long cur=Math.max(intervalFor(host),penaltyInterval.getOrDefault(host,0L));
        penaltyInterval.put(host,Math.min(60000L,Math.max(2000L,cur*2)));
        log.warn("域名 {} 返回 429，退避 {}ms，惩罚间隔 {}ms",host,backoffMs,penaltyInterval.get(host));
    }
    public void onSuccess(String url){
        String host=hostOf(url); if(host!=null) penaltyInterval.remove(host);
    }
    /**
     * 请求许可：单域名并发信号量 + 限速/429退避等待。调用方须 close 释放并发名额。
     * 用法 try(var permit=acquirePermit(url,overrideMs)){ 发请求 }
     */
    public AutoCloseable acquirePermit(String url,long overrideMs){
        String host=hostOf(url);
        java.util.concurrent.Semaphore sem=null;
        if(host!=null&&maxConcurrency>0&&defaultIntervalMs(host)>=0
                &&!host.equals("localhost")&&!host.equals("127.0.0.1")){
            sem=semaphores.computeIfAbsent(host,k->new java.util.concurrent.Semaphore(maxConcurrency,true));
            try{ sem.acquire(); }catch(InterruptedException e){ Thread.currentThread().interrupt(); }
        }
        acquire(url,overrideMs);
        java.util.concurrent.Semaphore held=sem;
        return ()->{ if(held!=null) held.release(); };
    }
}

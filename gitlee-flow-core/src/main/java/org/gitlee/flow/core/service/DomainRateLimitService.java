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
 * 公平调度：同域名等待者按流程（flowKey）做最少服务优先（least-served-first，同数按到达序），
 * 单个流程洪泛排队不能饿死其他流程——后到但服务次数少的流程会插到洪泛流程的超额请求之前；
 * 间隔等待与并发名额在同一公平队列内裁决，不再锁内 sleep 抢占 monitor。
 */
@Service
public class DomainRateLimitService {
    private static final Logger log=LoggerFactory.getLogger(DomainRateLimitService.class);
    private final DomainRateLimitRepository repo;
    private final Map<String,HostGate> gates=new ConcurrentHashMap<>();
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
    /** 请求前等待；返回实际等待 ms。overrideMs 为节点级间隔（与配置取较大者）。flowKey 为公平调度分组（流程名/执行 id）。 */
    public long acquire(String url,long overrideMs){ return acquire(url,overrideMs,null); }
    public long acquire(String url,long overrideMs,String flowKey){
        AutoCloseable permit=grant(url,overrideMs,flowKey,false);
        try{ permit.close(); }catch(Exception ignore){}
        return lastWaitMs.get();
    }
    private final ThreadLocal<Long> lastWaitMs=ThreadLocal.withInitial(()->0L);

    /**
     * 公平门控核心：间隔（配置/节点/429 惩罚取最大）+ 429 退避 + 单域名并发上限统一排队。
     * 选票规则：已服务次数最少的 flowKey 优先，同数按到达序（FIFO）；队列清空时服务计数清零，
     * 避免历史计数长期惩罚某流程。holdPermit=true 时占用并发名额直至 close。
     * 等待被中断时抛 CancellationException 且不推进共享状态、不泄漏名额。
     */
    private AutoCloseable grant(String url,long overrideMs,String flowKey,boolean holdPermit){
        String host=hostOf(url); lastWaitMs.set(0L);
        if(host==null) return ()->{};
        boolean local=host.equals("localhost")||host.equals("127.0.0.1")||host.equals("::1");
        long interval=Math.max(Math.max(intervalFor(host),Math.max(0,overrideMs)),
                penaltyInterval.getOrDefault(host,0L));
        int concurrency=local?0:maxConcurrency;
        long backoff=backoffUntil.getOrDefault(host,0L);
        if(interval<=0&&concurrency<=0&&backoff<=System.currentTimeMillis()) return ()->{};
        HostGate gate=gates.computeIfAbsent(host,k->new HostGate());
        String flow=StringUtils.defaultIfBlank(flowKey,"default");
        long start=System.currentTimeMillis();
        synchronized(gate){
            Ticket ticket=new Ticket(flow,gate.nextSeq++);
            gate.queue.add(ticket);
            try{
                while(true){
                    long now=System.currentTimeMillis();
                    long earliest=Math.max(gate.nextSlotAt,backoffUntil.getOrDefault(host,0L));
                    boolean concurrencyOk=concurrency<=0||gate.running<concurrency;
                    if(concurrencyOk&&now>=earliest&&gate.chosen()==ticket){
                        gate.queue.remove(ticket);
                        gate.served.merge(flow,1,Integer::sum);
                        if(gate.queue.isEmpty()) gate.served.clear();
                        gate.nextSlotAt=now+Math.max(0,interval);
                        if(holdPermit&&concurrency>0) gate.running++;
                        gate.notifyAll();
                        lastWaitMs.set(Math.max(0,now-start));
                        if(holdPermit&&concurrency>0){
                            return ()->{ synchronized(gate){ gate.running=Math.max(0,gate.running-1); gate.notifyAll(); } };
                        }
                        return ()->{};
                    }
                    long waitMs=earliest-now;
                    // 并发满或未轮到时短轮询等 notify；到点未轮到同样等 notify（选票变化会 notify）
                    gate.wait(waitMs>0?Math.min(waitMs,1000L):50L);
                }
            }catch(InterruptedException e){
                gate.queue.remove(ticket);
                if(gate.queue.isEmpty()) gate.served.clear();
                gate.notifyAll();
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CancellationException("域名限速等待被取消/超时中断");
            }
        }
    }
    /** 公平选票纯函数：服务次数最少优先，同数到达序小优先。返回被选 flowKey（测试用）。 */
    static String chooseFlow(Map<String,Integer> served,List<String> queuedFlowsInArrivalOrder){
        String best=null; int bestServed=Integer.MAX_VALUE;
        for(String f:queuedFlowsInArrivalOrder){
            int n=served.getOrDefault(f,0);
            if(n<bestServed){ bestServed=n; best=f; }
        }
        return best;
    }
    private static final class Ticket{
        final String flow; final long seq;
        Ticket(String flow,long seq){this.flow=flow;this.seq=seq;}
    }
    private static final class HostGate{
        final List<Ticket> queue=new ArrayList<>();
        final Map<String,Integer> served=new HashMap<>();
        long nextSeq=0; long nextSlotAt=0; int running=0;
        Ticket chosen(){
            Ticket best=null; int bestServed=Integer.MAX_VALUE;
            for(Ticket t:queue){
                int n=served.getOrDefault(t.flow,0);
                if(n<bestServed){ bestServed=n; best=t; }
            }
            return best;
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
     * 请求许可：单域名并发上限 + 限速/429退避等待（同一公平队列裁决）。调用方须 close 释放并发名额。
     * 用法 try(var permit=acquirePermit(url,overrideMs,flowKey)){ 发请求 }
     */
    public AutoCloseable acquirePermit(String url,long overrideMs){ return acquirePermit(url,overrideMs,null); }
    public AutoCloseable acquirePermit(String url,long overrideMs,String flowKey){
        return grant(url,overrideMs,flowKey,true);
    }
}

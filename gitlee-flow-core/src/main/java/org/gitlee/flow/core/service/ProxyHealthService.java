package org.gitlee.flow.core.service;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.gitlee.flow.core.model.ProxyConfig;
import org.gitlee.flow.core.service.ProxyPoolService.ProxyEntry;
import org.springframework.stereotype.Service;
/**
 * 代理池健康检查：对全局池条目做 TCP 连通探测（不发 HTTP，避免依赖目标站），
 * 记录状态 up/down、延迟 ms、检查时间（进程内保存，重启后需重新检查）。
 */
@Service
public class ProxyHealthService {
    private final ProxyPoolService proxyPool;
    private final Map<String,Map<String,Object>> last=new ConcurrentHashMap<>();
    public ProxyHealthService(ProxyPoolService proxyPool){this.proxyPool=proxyPool;}
    static String key(String protocol,String host,Integer port){return protocol+"://"+host+":"+port;}
    /** 全局池 + 健康状态展示（DB 条目含 id/enabled，配置条目标记 source=config） */
    public List<Map<String,Object>> listWithHealth(){
        List<Map<String,Object>> out=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(ProxyConfig c:proxyPool.listAll()){
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("id",c.getId()); m.put("source","db"); m.put("display",c.getDisplay());
            m.put("host",c.getHost()); m.put("port",c.getPort()); m.put("protocol",c.getProtocol());
            m.put("enabled",c.getEnabled()); m.put("remark",c.getRemark());
            m.putAll(healthOf(key(c.getProtocol(),c.getHost(),c.getPort())));
            out.add(m); seen.add(key(c.getProtocol(),c.getHost(),c.getPort()));
        }
        for(ProxyEntry e:proxyPool.globalPool()){
            String k=key(e.protocol(),e.host(),e.port());
            if(seen.contains(k)) continue;
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("id",null); m.put("source","config"); m.put("display",e.display());
            m.put("host",e.host()); m.put("port",e.port()); m.put("protocol",e.protocol());
            m.put("enabled","1"); m.put("remark","配置文件 gitlee.proxy.pool");
            m.putAll(healthOf(k));
            out.add(m);
        }
        return out;
    }
    private Map<String,Object> healthOf(String k){
        Map<String,Object> h=last.get(k);
        if(h!=null) return h;
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("health","unknown"); m.put("latencyMs",null); m.put("checkedAt",null); m.put("healthMessage","尚未检查");
        return m;
    }
    /** 检查全部全局池条目（并发，单条超时 timeoutMs 默认 3000） */
    public List<Map<String,Object>> checkAll(int timeoutMs){
        int t=Math.min(10000,Math.max(300,timeoutMs<=0?3000:timeoutMs));
        List<ProxyEntry> pool=proxyPool.globalPool();
        // DB 中禁用条目也一并检查，便于启用前验证
        Map<String,ProxyEntry> targets=new LinkedHashMap<>();
        for(ProxyEntry e:pool) targets.put(key(e.protocol(),e.host(),e.port()),e);
        for(ProxyConfig c:proxyPool.listAll())
            targets.putIfAbsent(key(c.getProtocol(),c.getHost(),c.getPort()),
                new ProxyEntry(c.getProtocol(),c.getHost(),c.getPort(),c.getUsername(),c.getPassword()));
        ExecutorService es=Executors.newFixedThreadPool(Math.min(16,Math.max(1,targets.size())));
        List<Future<?>> futures=new ArrayList<>();
        for(Map.Entry<String,ProxyEntry> en:targets.entrySet()){
            futures.add(es.submit(()->{ last.put(en.getKey(),probe(en.getValue(),t)); return null; }));
        }
        for(Future<?> f:futures){ try{f.get(t+2000L,TimeUnit.MILLISECONDS);}catch(Exception ignore){} }
        es.shutdownNow();
        return listWithHealth();
    }
    static Map<String,Object> probe(ProxyEntry e,int timeoutMs){
        Map<String,Object> m=new LinkedHashMap<>();
        long start=System.currentTimeMillis();
        try(Socket s=new Socket()){
            s.connect(new InetSocketAddress(e.host(),e.port()),timeoutMs);
            m.put("health","up"); m.put("latencyMs",System.currentTimeMillis()-start);
            m.put("healthMessage","TCP 连通");
        }catch(Exception ex){
            m.put("health","down"); m.put("latencyMs",null);
            m.put("healthMessage",ex.getClass().getSimpleName()+": "+ex.getMessage());
        }
        m.put("checkedAt",new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
        return m;
    }
}

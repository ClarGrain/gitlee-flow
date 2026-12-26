package org.gitlee.flow.core.service;
import java.util.*;
import java.util.concurrent.*;
/** 组5审查修复离线测试：绑定确认 / 密钥轮换 / 探活熔断 / 共享限速公平。java -cp ... CredentialRateFixTest */
public class CredentialRateFixTest {
    static void eq(Object a,Object b,String m){if(!Objects.equals(a,b))throw new AssertionError(m+" expect="+b+" actual="+a);}
    static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
    static void throws_(Runnable r,String m){try{r.run();}catch(RuntimeException e){return;}throw new AssertionError(m+" 应抛错");}
    public static void main(String[] args) throws Exception {
        // ---- 密钥：无硬编码回退，fail-closed ----
        CredentialCrypto noKey=new CredentialCrypto("",null,false);
        ok(!noKey.isKeyConfigured(),"no key not configured");
        throws_ (()->noKey.encrypt("x"),"无密钥加密应拒绝");
        // 显式开发模式：随机临时密钥可用但非已配置
        CredentialCrypto dev=new CredentialCrypto("",null,true);
        ok(dev.isDevKey()&&!dev.isKeyConfigured(),"dev key flag");
        eq(dev.decrypt(dev.encrypt("a=1")),"a=1","dev roundtrip");

        // ---- 密钥轮换：旧密文可解、新写入用新密钥、keyId 标识 ----
        CredentialCrypto oldCrypto=new CredentialCrypto("old-passphrase-for-test");
        String oldCipher=oldCrypto.encrypt("sessionid=abc");
        ok(oldCipher.startsWith("v2:"),"v2 cipher");
        CredentialCrypto rotated=new CredentialCrypto("new-passphrase-for-test","old-passphrase-for-test",false);
        eq(rotated.decrypt(oldCipher),"sessionid=abc","旧密钥密文轮换期可解");
        ok(!rotated.isCurrentKey(oldCipher),"旧密文待迁移");
        String newCipher=rotated.encrypt("sessionid=abc");
        ok(rotated.isCurrentKey(newCipher),"新密文用当前密钥");
        ok(!newCipher.equals(oldCipher),"cipher differs");
        // 只配新密钥时旧密文不可解（须配 previous）
        throws_ (()->new CredentialCrypto("new-passphrase-for-test").decrypt(oldCipher),"未配旧密钥应解不开");
        // v1 旧格式仍可解（用当前密钥手工构造 v1 密文）
        String v1="v1:"+oldCipher.split(":",4)[2]+":"+oldCipher.split(":",4)[3];
        eq(oldCrypto.decrypt(v1),"sessionid=abc","v1 legacy decrypt");

        // ---- 绑定确认 ----
        ok(CredentialService.bindingAllowed("流程A,流程B","流程B",false),"名单内放行");
        ok(!CredentialService.bindingAllowed("流程A","流程B",false),"名单外拒绝（不能任意引用他人凭据）");
        ok(!CredentialService.bindingAllowed("流程A",null,false),"未知流程拒绝已绑定凭据");
        ok(CredentialService.bindingAllowed("*","任意流程",false),"显式共享放行");
        ok(CredentialService.bindingAllowed(null,"任意流程",false),"未绑定兼容放行");
        ok(!CredentialService.bindingAllowed(null,"任意流程",true),"严格模式未绑定拒绝");
        ok(CredentialService.domainAllowed("example.com","www.example.com"),"子域放行");
        ok(CredentialService.domainAllowed("*.example.com","example.com"),"裸域放行");
        ok(!CredentialService.domainAllowed("example.com","evil-example.com"),"仿冒域拒绝");
        ok(!CredentialService.domainAllowed("example.com","attacker.test"),"异域拒绝发登录态");
        ok(CredentialService.domainAllowed(null,"anything.test"),"未设域名不限");

        // ---- 探活熔断：单次失败不拦截，连续 N 次才熔断，冷却后恢复，成功清零 ----
        long now=System.currentTimeMillis();
        ok(!CredentialService.probeBlocked(1,new Date(now),3,1800000L,now),"单次失败不拦截");
        ok(!CredentialService.probeBlocked(2,new Date(now),3,1800000L,now),"两次失败不拦截");
        ok(CredentialService.probeBlocked(3,new Date(now),3,1800000L,now),"连续3次熔断");
        ok(!CredentialService.probeBlocked(3,new Date(now-1800001L),3,1800000L,now),"冷却期满自动恢复");
        ok(!CredentialService.probeBlocked(null,new Date(now),3,1800000L,now),"旧数据无计数不拦截");
        eq(CredentialService.nextFailCount(2,"dead"),3,"dead 累加");
        eq(CredentialService.nextFailCount(2,"alive"),0,"alive 清零");
        eq(CredentialService.nextFailCount(2,"unknown"),2,"unknown 误报不计数");

        // ---- 限速公平：选票纯函数 ----
        eq(DomainRateLimitService.chooseFlow(Map.of("A",5,"B",0),List.of("A","A","B")),"B","最少服务优先");
        eq(DomainRateLimitService.chooseFlow(Map.of(),List.of("A","B")),"A","同数 FIFO");

        // ---- 限速公平：A 洪泛排队时 B 不被饿死 ----
        DomainRateLimitService rate=new DomainRateLimitService(null);
        // repo 为 null 时 intervalFor 走默认（字段未注入 defaultQps=0），用 override 间隔驱动排队
        String url="https://fair.example.test/list";
        List<String> order=Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool=Executors.newFixedThreadPool(8);
        List<Future<?>> futures=new ArrayList<>();
        for(int i=0;i<6;i++){
            futures.add(pool.submit(()->{ rate.acquire(url,80,"flowA"); order.add("A"); return null; }));
        }
        Thread.sleep(30); // 让 A 先占满队列
        futures.add(pool.submit(()->{ rate.acquire(url,80,"flowB"); order.add("B"); return null; }));
        for(Future<?> f:futures) f.get(10,TimeUnit.SECONDS);
        pool.shutdownNow();
        int bIndex=order.indexOf("B");
        ok(bIndex>=0&&bIndex<=2,"B 不应被 A 洪泛饿死到队尾，order="+order);

        // ---- 限速间隔仍生效（同流程串行间隔）----
        DomainRateLimitService rate2=new DomainRateLimitService(null);
        long t0=System.currentTimeMillis();
        rate2.acquire("https://pace.example.test/",60,"flowA");
        rate2.acquire("https://pace.example.test/",60,"flowA");
        rate2.acquire("https://pace.example.test/",60,"flowA");
        long elapsed=System.currentTimeMillis()-t0;
        ok(elapsed>=110,"间隔限速生效 elapsed="+elapsed);

        System.out.println("ALL PASS");
    }
}

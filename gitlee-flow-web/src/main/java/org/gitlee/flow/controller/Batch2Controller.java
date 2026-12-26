package org.gitlee.flow.controller;
import java.text.SimpleDateFormat;
import java.util.*;
import org.gitlee.flow.core.service.*;
import org.gitlee.flow.model.JsonBean;
import org.springframework.web.bind.annotation.*;
/**
 * 第二批接口（独立文件，降低与并行改动的冲突）：
 * POST /gitlee/selector/test          {url?,html?,selector,type?=auto|css|xpath,limit?=10}
 * GET  /gitlee/credentials            脱敏列表 + keyConfigured/warnDays
 * POST /gitlee/credentials/save       {id?,name,type,domain,secret?(留空不改),expiresAt?,enabled,remark}
 * POST /gitlee/credentials/remove?id= /enable?id=&enabled=
 * GET  /gitlee/credentials/expiry     到期汇总（同时落告警中心）
 * POST /gitlee/run-params             {id,params?,limit?,trial?,async?} 参数化运行/试跑
 * GET  /gitlee/rate-limits            域名限速列表
 * POST /gitlee/rate-limits/save       {id?,domain,qps?,intervalMs?,enabled,remark}
 * POST /gitlee/rate-limits/remove?id=
 * GET  /gitlee/robots/check?url=&userAgent=  robots 提示（不拦截）
 * GET  /gitlee/proxies/health         代理池+健康状态；POST /gitlee/proxies/health/check 立即检查
 */
@RestController
@RequestMapping("/gitlee")
public class Batch2Controller {
    private final SelectorTestService selectorTest;
    private final CredentialService credentials;
    private final ParameterizedRunService paramRun;
    private final DomainRateLimitService rateLimits;
    private final RobotsService robots;
    private final ProxyHealthService proxyHealth;
    private final FlowTransferService flowTransfer;
    public Batch2Controller(SelectorTestService s,CredentialService c,ParameterizedRunService p,
            DomainRateLimitService r,RobotsService rb,ProxyHealthService ph,FlowTransferService ft){
        selectorTest=s; credentials=c; paramRun=p; rateLimits=r; robots=rb; proxyHealth=ph; flowTransfer=ft;
    }
    @PostMapping("/selector/test")
    public JsonBean<Map<String,Object>> selectorTest(@RequestBody Map<String,Object> body){
        try{
            return new JsonBean<>(selectorTest.test(str(body.get("url")),str(body.get("html")),
                str(body.get("selector")),str(body.get("type")),intOf(body.get("limit"),10)));
        }catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/credentials")
    public JsonBean<Map<String,Object>> credentialList(){
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("items",credentials.listMasked());
        m.put("keyConfigured",credentials.keyConfigured());
        m.put("keyDevMode",credentials.keyDevMode());
        m.put("warnDays",credentials.warnDays());
        return new JsonBean<>(m);
    }
    @PostMapping("/credentials/save")
    public JsonBean<Map<String,Object>> credentialSave(@RequestBody Map<String,Object> b){
        try{
            Date expires=null;
            String ex=str(b.get("expiresAt"));
            if(ex!=null&&!ex.isBlank()){
                ex=ex.trim().replace("T"," ");
                if(ex.length()==16) ex=ex+":00";
                expires=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").parse(ex);
            }
            return new JsonBean<>(credentials.save(str(b.get("id")),str(b.get("name")),str(b.get("type")),
                str(b.get("domain")),str(b.get("secret")),expires,str(b.get("enabled")),str(b.get("remark")),
                str(b.get("probeUrl")),str(b.get("probeKeyword")),str(b.get("allowedFlows"))));
        }catch(Exception e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @PostMapping("/credentials/remove")
    public JsonBean<Void> credentialRemove(@RequestParam String id){ credentials.remove(id); return new JsonBean<>(null); }
    @PostMapping("/credentials/enable")
    public JsonBean<Map<String,Object>> credentialEnable(@RequestParam String id,@RequestParam(defaultValue="1") String enabled){
        try{ return new JsonBean<>(credentials.setEnabled(id,"1".equals(enabled))); }
        catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/credentials/expiry")
    public JsonBean<Map<String,Object>> credentialExpiry(){ return new JsonBean<>(credentials.expirySummary()); }

    @PostMapping("/run-params")
    public JsonBean<Map<String,Object>> runParams(@RequestBody Map<String,Object> b){
        try{
            @SuppressWarnings("unchecked")
            Map<String,Object> params=b.get("params") instanceof Map ? (Map<String,Object>)b.get("params") : null;
            Integer limit=b.get("limit")==null?null:intOf(b.get("limit"),0);
            boolean trial=boolOf(b.get("trial")), async=boolOf(b.get("async"));
            return new JsonBean<>(paramRun.run(str(b.get("id")),params,limit,trial,async));
        }catch(Exception e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/rate-limits")
    public JsonBean<List<Map<String,Object>>> rateList(){ return new JsonBean<>(rateLimits.list()); }
    @PostMapping("/rate-limits/save")
    public JsonBean<Map<String,Object>> rateSave(@RequestBody Map<String,Object> b){
        try{
            Double qps=b.get("qps")==null||String.valueOf(b.get("qps")).isBlank()?null:Double.valueOf(String.valueOf(b.get("qps")));
            Long ms=b.get("intervalMs")==null||String.valueOf(b.get("intervalMs")).isBlank()?null:Long.valueOf(String.valueOf(b.get("intervalMs")).split("\\.")[0]);
            return new JsonBean<>(rateLimits.save(str(b.get("id")),str(b.get("domain")),qps,ms,str(b.get("enabled")),str(b.get("remark"))));
        }catch(Exception e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @PostMapping("/rate-limits/remove")
    public JsonBean<Void> rateRemove(@RequestParam String id){ rateLimits.remove(id); return new JsonBean<>(null); }
    @GetMapping("/robots/check")
    public JsonBean<Map<String,Object>> robotsCheck(@RequestParam String url,@RequestParam(required=false) String userAgent){
        try{ return new JsonBean<>(robots.check(url,userAgent)); }
        catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/proxies/health")
    public JsonBean<List<Map<String,Object>>> proxyHealth(){ return new JsonBean<>(proxyHealth.listWithHealth()); }
    @PostMapping("/proxies/health/check")
    public JsonBean<List<Map<String,Object>>> proxyHealthCheck(@RequestParam(required=false) Integer timeoutMs){
        return new JsonBean<>(proxyHealth.checkAll(timeoutMs==null?3000:timeoutMs));
    }

    @PostMapping("/credentials/probe")
    public JsonBean<Map<String,Object>> credentialProbe(@RequestParam String id){
        try{ return new JsonBean<>(credentials.probe(id)); }
        catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @PostMapping("/import/preview")
    public JsonBean<Map<String,Object>> importPreview(@RequestBody Map<String,Object> data){
        try{ return new JsonBean<>(flowTransfer.importPreview(data)); }
        catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/param-schema")
    public JsonBean<List<Map<String,Object>>> paramSchema(@RequestParam String id){
        return new JsonBean<>(paramRun.paramSchema(id));
    }
    @GetMapping("/run-history")
    public JsonBean<List<Map<String,Object>>> runHistory(@RequestParam String flowId){
        return new JsonBean<>(paramRun.history(flowId));
    }
    @PostMapping("/run-rerun")
    public JsonBean<Map<String,Object>> runRerun(@RequestBody Map<String,Object> b){
        try{ return new JsonBean<>(paramRun.rerun(str(b.get("historyId")),boolOf(b.get("async")))); }
        catch(Exception e){ return new JsonBean<>(0,e.getMessage()); }
    }
    @GetMapping("/trials")
    public JsonBean<List<Map<String,Object>>> trials(@RequestParam String flowId){
        return new JsonBean<>(paramRun.trials(flowId));
    }
    @PostMapping("/trials/promote")
    public JsonBean<Map<String,Object>> trialPromote(@RequestParam String trialId){
        try{ return new JsonBean<>(paramRun.promoteTrial(trialId)); }
        catch(IllegalArgumentException e){ return new JsonBean<>(0,e.getMessage()); }
    }
    static String str(Object o){return o==null?null:String.valueOf(o);}
    static int intOf(Object o,int dflt){try{return o==null?dflt:Integer.parseInt(String.valueOf(o).split("\\.")[0]);}catch(Exception e){return dflt;}}
    static boolean boolOf(Object o){return o!=null&&("true".equalsIgnoreCase(String.valueOf(o))||"1".equals(String.valueOf(o)));}
}

package org.gitlee.flow.security;
import java.util.*;
import jakarta.servlet.http.*;
import org.gitlee.flow.core.service.AuditService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
/**
 * 登录与角色拦截（Session）。gitlee.auth.enabled=false 时整体关闭（演示/内网）。
 * 角色：viewer 只读；editor 可编辑运行；admin 另可管用户与看审计。
 * 写操作自动记审计（登录/登出在 AuthController 单独记）。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {
    public static final String SESSION_USER="GF_USER", SESSION_ROLE="GF_ROLE";
    private static final List<String> MUTATING=List.of(
        "/gitlee/save","/gitlee/remove","/gitlee/start","/gitlee/stop","/gitlee/run","/gitlee/copy",
        "/gitlee/import","/gitlee/cron","/gitlee/version/rollback",
        "/datasource/save","/datasource/remove","/datasource/test",
        "/gitlee/proxies/save","/gitlee/proxies/remove","/gitlee/proxies/enable","/rest/run/",
        "/alerts/rules/save","/alerts/rules/remove","/alerts/records/ack",
        "/selector-health/check","/templates/import","/ai/config/save",
        "/gitlee/credentials/save","/gitlee/credentials/remove","/gitlee/credentials/enable",
        "/gitlee/run-params","/gitlee/rate-limits/save","/gitlee/rate-limits/remove",
        "/gitlee/debug/","/gitlee/api-keys","/gitlee/export-tasks");
    @Value("${gitlee.auth.enabled:true}") private boolean enabled;
    private final AuditService audit;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.gitlee.flow.core.service.ApiKeyService apiKeyService;
    public AuthInterceptor(AuditService audit){this.audit=audit;}
    public boolean isEnabled(){return enabled;}

    @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse resp,Object handler) throws Exception{
        if(!enabled) return true;
        String path=req.getRequestURI();
        if(path.equals("/login.html")||path.startsWith("/auth/login")||path.startsWith("/css/")
            ||path.startsWith("/js/")||path.startsWith("/resources/")||path.equals("/favicon.ico")
            ||path.equals("/error")) return true;
        // 异步导出签名下载链接：免登录，控制器内验签+过期校验
        if("GET".equals(req.getMethod()) && path.matches("/gitlee/export-tasks/[^/]+/download")) return true;
        HttpSession session=req.getSession(false);
        String user=session==null?null:(String)session.getAttribute(SESSION_USER);
        String role=session==null?null:(String)session.getAttribute(SESSION_ROLE);
        if(user==null){
            // 只读 API Key：数据出口 GET 接口可用 X-API-Key 访问（限速429+审计）
            String apiKey=req.getHeader("X-API-Key");
            if(apiKey!=null && "GET".equals(req.getMethod()) && isApiKeyReadable(path) && apiKeyService!=null){
                try{
                    org.gitlee.flow.core.model.ApiKey key=apiKeyService.authenticate(apiKey);
                    if(key!=null){
                        audit.record("api-key:"+key.getName(),"API只读查询",path,"GET "+path,req.getRemoteAddr());
                        return true;
                    }
                    json(resp,401,"API Key 无效或已禁用"); return false;
                }catch(org.gitlee.flow.core.service.ApiKeyService.RateLimitException e){
                    json(resp,429,e.getMessage()); return false;
                }
            }
            if(isApi(path)){ json(resp,401,"未登录"); }
            else resp.sendRedirect("/login.html");
            return false;
        }
        if((path.startsWith("/auth/users")||path.startsWith("/auth/audit")) && !"admin".equals(role)){
            json(resp,403,"需要管理员权限"); return false;
        }
        if("viewer".equals(role) && isMutating(path)){
            json(resp,403,"只读角色不能执行写操作"); return false;
        }
        return true;
    }
    @Override public void afterCompletion(HttpServletRequest req,HttpServletResponse resp,Object handler,Exception ex){
        if(!enabled) return;
        String path=req.getRequestURI();
        if(!isMutating(path)||resp.getStatus()>=400) return;
        HttpSession session=req.getSession(false);
        String user=session==null?"":String.valueOf(session.getAttribute(SESSION_USER));
        String target=firstNonBlank(req.getParameter("id"),req.getParameter("name"),req.getParameter("username"));
        audit.record(user,actionName(path),target,req.getMethod()+" "+path,req.getRemoteAddr());
    }
    static boolean isMutating(String path){
        for(String m:MUTATING) if(path.startsWith(m)) return true;
        if(path.startsWith("/gitlee/executions/") && (path.endsWith("/resume")||path.endsWith("/pause")
            ||path.endsWith("/unpause")||path.endsWith("/cancel"))) return true;
        return false;
    }
    /** API Key 只读放行的数据出口 GET 路径 */
    static boolean isApiKeyReadable(String path){
        return path.matches("/gitlee/executions/[^/]+/outputs(\\.csv|\\.jsonl)?")
            || path.matches("/gitlee/flows/[^/]+/outputs(\\.csv|\\.jsonl)?");
    }
    static boolean isApi(String path){
        return path.startsWith("/gitlee")||path.startsWith("/dashboard")||path.startsWith("/datasource")
            ||path.startsWith("/rest")||path.startsWith("/auth")||path.startsWith("/alerts")
            ||path.startsWith("/selector-health")||path.startsWith("/templates")||path.startsWith("/ai");
    }
    static String actionName(String path){
        if(path.contains("/save")) return "保存";
        if(path.contains("/remove")) return "删除";
        if(path.contains("/start")) return "启动调度";
        if(path.contains("/stop")) return "停止调度";
        if(path.contains("/run")) return "运行流程";
        if(path.contains("/copy")) return "复制流程";
        if(path.contains("/import")) return "导入流程";
        if(path.contains("/cron")) return "修改Cron";
        if(path.contains("/rollback")) return "版本回滚";
        if(path.contains("/test")) return "测试数据源";
        if(path.contains("/enable")) return "启停代理";
        if(path.contains("/ack")) return "确认告警";
        return "写操作";
    }
    private static String firstNonBlank(String... vs){
        for(String v:vs) if(v!=null&&!v.isBlank()) return v;
        return "";
    }
    private static void json(HttpServletResponse resp,int status,String msg) throws Exception{
        resp.setStatus(status); resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write("{\"code\":"+status+",\"message\":\""+msg+"\"}");
    }
}

package org.gitlee.flow.controller;
import java.util.*;
import jakarta.servlet.http.*;
import org.gitlee.flow.core.service.*;
import org.gitlee.flow.security.AuthInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
/** 登录/登出/当前用户 + 管理员用户管理与审计查询。 */
@RestController
@RequestMapping("/auth")
public class AuthController {
    private final UserService users; private final AuditService audit;
    @Value("${gitlee.auth.enabled:true}") private boolean authEnabled;
    public AuthController(UserService users,AuditService audit){this.users=users;this.audit=audit;}

    @PostMapping("/login")
    public Map<String,Object> login(@RequestBody Map<String,String> body,HttpServletRequest req){
        Map<String,Object> u=users.authenticate(body.get("username"),body.get("password"));
        if(u==null){
            audit.record(body.getOrDefault("username",""),"登录失败","","",req.getRemoteAddr());
            throw new IllegalArgumentException("用户名或密码错误");
        }
        HttpSession s=req.getSession(true);
        s.setAttribute(AuthInterceptor.SESSION_USER,u.get("username"));
        s.setAttribute(AuthInterceptor.SESSION_ROLE,u.get("role"));
        audit.record((String)u.get("username"),"登录","","",req.getRemoteAddr());
        return u;
    }
    @PostMapping("/logout")
    public Map<String,Object> logout(HttpServletRequest req){
        HttpSession s=req.getSession(false);
        String user=s==null?"":String.valueOf(s.getAttribute(AuthInterceptor.SESSION_USER));
        if(s!=null) s.invalidate();
        audit.record(user,"登出","","",req.getRemoteAddr());
        return Map.of("ok",true);
    }
    @GetMapping("/me")
    public Map<String,Object> me(HttpServletRequest req){
        Map<String,Object> r=new LinkedHashMap<>();
        r.put("authEnabled",authEnabled);
        HttpSession s=req.getSession(false);
        r.put("username",s==null?null:s.getAttribute(AuthInterceptor.SESSION_USER));
        r.put("role",s==null?null:s.getAttribute(AuthInterceptor.SESSION_ROLE));
        return r;
    }
    @GetMapping("/users") public List<Map<String,Object>> listUsers(){ return users.list(); }
    @PostMapping("/users")
    public Map<String,Object> createUser(@RequestBody Map<String,String> b,HttpServletRequest req){
        users.create(b.get("username"),b.get("password"),b.getOrDefault("role","viewer"));
        audit.record(current(req),"新建用户",b.get("username"),"role="+b.get("role"),req.getRemoteAddr());
        return Map.of("ok",true);
    }
    @PostMapping("/users/role")
    public Map<String,Object> userRole(@RequestBody Map<String,String> b,HttpServletRequest req){
        users.updateRole(b.get("username"),b.get("role"));
        audit.record(current(req),"修改角色",b.get("username"),"role="+b.get("role"),req.getRemoteAddr());
        return Map.of("ok",true);
    }
    @PostMapping("/users/enabled")
    public Map<String,Object> userEnabled(@RequestBody Map<String,Object> b,HttpServletRequest req){
        boolean en=Boolean.TRUE.equals(b.get("enabled"));
        users.setEnabled(String.valueOf(b.get("username")),en);
        audit.record(current(req),en?"启用用户":"禁用用户",String.valueOf(b.get("username")),"",req.getRemoteAddr());
        return Map.of("ok",true);
    }
    @PostMapping("/users/password")
    public Map<String,Object> userPassword(@RequestBody Map<String,String> b,HttpServletRequest req){
        users.resetPassword(b.get("username"),b.get("password"));
        audit.record(current(req),"重置密码",b.get("username"),"",req.getRemoteAddr());
        return Map.of("ok",true);
    }
    @GetMapping("/audit")
    public Map<String,Object> auditList(@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(required=false) String keyword){
        return audit.list(page,size,keyword);
    }
    static String current(HttpServletRequest req){
        HttpSession s=req.getSession(false);
        Object u=s==null?null:s.getAttribute(AuthInterceptor.SESSION_USER);
        return u==null?"":String.valueOf(u);
    }
}

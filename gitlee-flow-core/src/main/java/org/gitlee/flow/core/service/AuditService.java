package org.gitlee.flow.core.service;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
/** 操作审计：谁、何时、做了什么（登录/保存/删除/启停/回滚/用户管理等写操作）。 */
@Service
public class AuditService {
    private final JdbcTemplate jdbc;
    public AuditService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public void record(String username,String action,String target,String detail,String ip){
        try{
            jdbc.update("insert into sp_audit_log(id,username,action,target,detail,ip,create_date) values(?,?,?,?,?,?,now())",
                UUID.randomUUID().toString().replace("-",""),
                username==null?"":username,action==null?"":action,
                trunc(target,255),trunc(detail,512),ip==null?"":ip);
        }catch(Exception ignored){ /* 审计失败不阻断业务 */ }
    }
    public Map<String,Object> list(int page,int size,String keyword){
        String where=""; List<Object> args=new ArrayList<>();
        if(keyword!=null&&!keyword.isBlank()){
            where=" where username like ? or action like ? or target like ?";
            String kw="%"+keyword.trim()+"%"; args.add(kw); args.add(kw); args.add(kw);
        }
        Long total=jdbc.queryForObject("select count(*) from sp_audit_log"+where,Long.class,args.toArray());
        List<Object> q=new ArrayList<>(args); q.add(size); q.add((page-1)*size);
        List<Map<String,Object>> rows=jdbc.queryForList(
            "select username,action,target,detail,ip,create_date as createDate from sp_audit_log"
            +where+" order by create_date desc limit ? offset ?",q.toArray());
        Map<String,Object> r=new LinkedHashMap<>();
        r.put("total",total==null?0:total); r.put("rows",rows);
        return r;
    }
    private static String trunc(String s,int n){ if(s==null) return ""; return s.length()>n?s.substring(0,n):s; }
}

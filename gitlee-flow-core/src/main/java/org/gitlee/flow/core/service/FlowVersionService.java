package org.gitlee.flow.core.service;
import java.util.*;
import java.util.regex.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
/**
 * 流程版本管理：每次保存自动留版（sp_flow_version），支持列表/查看/diff 摘要/一键回滚（回滚本身也留版）。
 */
@Service
public class FlowVersionService {
    private final JdbcTemplate jdbc;
    public FlowVersionService(JdbcTemplate jdbc){this.jdbc=jdbc;}

    /** 记录一个新版本，返回版本号（同一流程内递增）。 */
    public synchronized int record(String flowId,String name,String xml,String cron,String remark,String createdBy){
        Integer max=jdbc.queryForObject("select max(version_no) from sp_flow_version where flow_id=?",Integer.class,flowId);
        int no=(max==null?0:max)+1;
        jdbc.update("insert into sp_flow_version(id,flow_id,version_no,name,xml,cron,remark,created_by,create_date)"
            +" values(?,?,?,?,?,?,?,?,now())",
            UUID.randomUUID().toString().replace("-",""),flowId,no,name,xml,cron,
            remark==null?"":remark,createdBy==null?"":createdBy);
        return no;
    }
    /** 版本列表（不含 xml 正文，含长度）。 */
    public List<Map<String,Object>> list(String flowId){
        return jdbc.queryForList("select version_no as versionNo,name,cron,remark,created_by as createdBy,"
            +"create_date as createDate,length(xml) as xmlLength from sp_flow_version where flow_id=? order by version_no desc",flowId);
    }
    public Map<String,Object> get(String flowId,int versionNo){
        List<Map<String,Object>> rows=jdbc.queryForList("select version_no as versionNo,name,xml,cron,remark,"
            +"created_by as createdBy,create_date as createDate from sp_flow_version where flow_id=? and version_no=?",flowId,versionNo);
        if(rows.isEmpty()) throw new IllegalArgumentException("版本不存在: v"+versionNo);
        return rows.get(0);
    }
    /** 回滚到指定版本：覆盖 sp_flow 的 name/xml，并把回滚结果记为新版本，返回新版本号。 */
    public int rollback(String flowId,int versionNo,String createdBy){
        Map<String,Object> v=get(flowId,versionNo);
        int n=jdbc.update("update sp_flow set name=?,xml=? where id=?",v.get("name"),v.get("xml"),flowId);
        if(n==0) throw new IllegalArgumentException("流程不存在: "+flowId);
        return record(flowId,(String)v.get("name"),(String)v.get("xml"),(String)v.get("cron"),
            "回滚到 v"+versionNo,createdBy);
    }
    /** XML diff 摘要：节点数/连线数/各 shape 数量变化 + 行级增删数。 */
    public static Map<String,Object> diffSummary(String xmlA,String xmlB){
        Map<String,Object> d=new LinkedHashMap<>();
        d.put("nodesFrom",count(xmlA,"vertex=\"1\"")); d.put("nodesTo",count(xmlB,"vertex=\"1\""));
        d.put("edgesFrom",count(xmlA,"edge=\"1\""));   d.put("edgesTo",count(xmlB,"edge=\"1\""));
        d.put("shapesFrom",shapeCounts(xmlA));        d.put("shapesTo",shapeCounts(xmlB));
        Set<String> a=lines(xmlA), b=lines(xmlB);
        Set<String> added=new HashSet<>(b); added.removeAll(a);
        Set<String> removed=new HashSet<>(a); removed.removeAll(b);
        d.put("linesAdded",added.size()); d.put("linesRemoved",removed.size());
        d.put("sizeFrom",xmlA==null?0:xmlA.length()); d.put("sizeTo",xmlB==null?0:xmlB.length());
        return d;
    }
    static int count(String s,String sub){
        if(s==null) return 0; int n=0,i=0;
        while((i=s.indexOf(sub,i))>=0){n++;i+=sub.length();}
        return n;
    }
    static Map<String,Integer> shapeCounts(String xml){
        Map<String,Integer> m=new TreeMap<>();
        if(xml==null) return m;
        Matcher mt=Pattern.compile("&quot;shape&quot;:&quot;([a-zA-Z]+)&quot;|\"shape\"\\s*:\\s*\"([a-zA-Z]+)\"").matcher(xml);
        while(mt.find()){String s=mt.group(1)!=null?mt.group(1):mt.group(2); m.merge(s,1,Integer::sum);}
        return m;
    }
    static Set<String> lines(String s){
        Set<String> set=new HashSet<>();
        if(s!=null) for(String l:s.split("\\n")){String t=l.trim(); if(!t.isEmpty()) set.add(t);}
        return set;
    }
}

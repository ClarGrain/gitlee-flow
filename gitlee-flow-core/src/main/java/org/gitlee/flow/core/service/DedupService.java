package org.gitlee.flow.core.service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
/**
 * 增量采集去重库：sp_dedup_record(scope,key_hash,key_value,flow_id,hit_count,create_date,update_date)。
 * scope 隔离不同流程/品类；key_hash=SHA-256(scope+key) 唯一索引，MySQL/H2 均可。
 */
@Service
public class DedupService {
    private final JdbcTemplate jdbc;
    public DedupService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public static String hash(String scope,String key){
        try{
            byte[] d=MessageDigest.getInstance("SHA-256")
                .digest(((scope==null?"":scope)+"\n"+(key==null?"":key)).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb=new StringBuilder();
            for(byte b:d) sb.append(String.format("%02x",b));
            return sb.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    /** 是否已采过（不写入）。 */
    public boolean seen(String scope,String key){
        Integer n=jdbc.queryForObject("select count(*) from sp_dedup_record where key_hash=?",
            Integer.class,hash(scope,key));
        return n!=null&&n>0;
    }
    /** 标记已采；返回 true=首次（新数据），false=已存在（同时 hit_count+1、刷新 update_date）。 */
    public boolean markIfNew(String scope,String key,String flowId){
        String h=hash(scope,key);
        if(seen(scope,key)){
            jdbc.update("update sp_dedup_record set hit_count=hit_count+1, update_date=now() where key_hash=?",h);
            return false;
        }
        String kv=key==null?"":key; if(kv.length()>512) kv=kv.substring(0,512);
        jdbc.update("insert into sp_dedup_record(id,scope,key_hash,key_value,flow_id,hit_count,create_date,update_date)"
            +" values(?,?,?,?,?,1,now(),now())",UUID.randomUUID().toString().replace("-",""),scope,h,kv,flowId);
        return true;
    }
    public long count(String scope){
        Long n=jdbc.queryForObject("select count(*) from sp_dedup_record where scope=?",Long.class,scope);
        return n==null?0:n;
    }
    public int clear(String scope){
        return jdbc.update("delete from sp_dedup_record where scope=?",scope);
    }
}

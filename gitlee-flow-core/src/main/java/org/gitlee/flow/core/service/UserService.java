package org.gitlee.flow.core.service;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
/**
 * 多用户与角色（admin/editor/viewer）。密码用 JDK 内置 PBKDF2-HmacSHA256（无第三方依赖），
 * 存储格式 pbkdf2$迭代次数$saltBase64$hashBase64。
 */
@Service
public class UserService {
    public static final Set<String> ROLES=Set.of("admin","editor","viewer");
    private static final int ITERATIONS=120000, KEY_BITS=256, SALT_BYTES=16;
    private final JdbcTemplate jdbc;
    public UserService(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public static String hashPassword(String password){
        try{
            byte[] salt=new byte[SALT_BYTES]; new SecureRandom().nextBytes(salt);
            byte[] hash=pbkdf2(password,salt,ITERATIONS);
            return "pbkdf2$"+ITERATIONS+"$"+Base64.getEncoder().encodeToString(salt)
                +"$"+Base64.getEncoder().encodeToString(hash);
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    public static boolean verifyPassword(String password,String stored){
        try{
            if(password==null||stored==null) return false;
            String[] p=stored.split("\\$");
            if(p.length!=4||!"pbkdf2".equals(p[0])) return false;
            byte[] salt=Base64.getDecoder().decode(p[2]);
            byte[] expect=Base64.getDecoder().decode(p[3]);
            byte[] actual=pbkdf2(password,salt,Integer.parseInt(p[1]));
            return MessageDigest.isEqual(expect,actual);
        }catch(Exception e){return false;}
    }
    private static byte[] pbkdf2(String password,byte[] salt,int iterations) throws Exception{
        PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt,iterations,KEY_BITS);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }
    public long count(){
        Long n=jdbc.queryForObject("select count(*) from sp_user",Long.class);
        return n==null?0:n;
    }
    /** 首次启动初始化默认管理员（已有用户则跳过），返回是否创建。 */
    public boolean ensureAdmin(String username,String password){
        if(count()>0) return false;
        create(username,password,"admin");
        return true;
    }
    public void create(String username,String password,String role){
        if(username==null||username.isBlank()) throw new IllegalArgumentException("用户名不能为空");
        if(password==null||password.length()<6) throw new IllegalArgumentException("密码至少 6 位");
        if(!ROLES.contains(role)) throw new IllegalArgumentException("角色不合法: "+role);
        Integer dup=jdbc.queryForObject("select count(*) from sp_user where username=?",Integer.class,username.trim());
        if(dup!=null&&dup>0) throw new IllegalArgumentException("用户已存在: "+username);
        jdbc.update("insert into sp_user(id,username,password_hash,role,enabled,create_date) values(?,?,?,?,'1',now())",
            UUID.randomUUID().toString().replace("-",""),username.trim(),hashPassword(password),role);
    }
    /** 校验登录，成功返回 {username,role}，失败返回 null。 */
    public Map<String,Object> authenticate(String username,String password){
        if(username==null) return null;
        List<Map<String,Object>> rows=jdbc.queryForList(
            "select username,password_hash as hash,role,enabled from sp_user where username=?",username.trim());
        if(rows.isEmpty()) return null;
        Map<String,Object> u=rows.get(0);
        if(!"1".equals(String.valueOf(u.get("enabled")))) return null;
        if(!verifyPassword(password,(String)u.get("hash"))) return null;
        jdbc.update("update sp_user set last_login=now() where username=?",username.trim());
        Map<String,Object> r=new LinkedHashMap<>();
        r.put("username",u.get("username")); r.put("role",u.get("role"));
        return r;
    }
    public List<Map<String,Object>> list(){
        return jdbc.queryForList("select username,role,enabled,create_date as createDate,last_login as lastLogin"
            +" from sp_user order by create_date");
    }
    public void updateRole(String username,String role){
        if(!ROLES.contains(role)) throw new IllegalArgumentException("角色不合法: "+role);
        if(jdbc.update("update sp_user set role=? where username=?",role,username)==0)
            throw new IllegalArgumentException("用户不存在: "+username);
    }
    public void setEnabled(String username,boolean enabled){
        if(jdbc.update("update sp_user set enabled=? where username=?",enabled?"1":"0",username)==0)
            throw new IllegalArgumentException("用户不存在: "+username);
    }
    public void resetPassword(String username,String password){
        if(password==null||password.length()<6) throw new IllegalArgumentException("密码至少 6 位");
        if(jdbc.update("update sp_user set password_hash=? where username=?",hashPassword(password),username)==0)
            throw new IllegalArgumentException("用户不存在: "+username);
    }
}

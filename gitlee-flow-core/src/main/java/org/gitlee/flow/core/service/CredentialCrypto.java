package org.gitlee.flow.core.service;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
/**
 * 凭据 AES-256-GCM 加解密。密钥只来自配置/环境变量，绝不硬编码、绝不入库：
 *   当前密钥：配置 gitlee.credential.key > 环境变量 GF_CREDENTIAL_KEY
 *   旧密钥（轮换期解密用，逗号分隔）：配置 gitlee.credential.previous-keys > 环境变量 GF_CREDENTIAL_KEY_PREVIOUS
 * 密钥可为 Base64 的 16/24/32 字节，或任意口令（SHA-256 派生为 256 位）。
 * 轮换流程：把旧密钥挪到 GF_CREDENTIAL_KEY_PREVIOUS、GF_CREDENTIAL_KEY 设新密钥后重启；
 * 新写入一律用新密钥，旧密文可解且在保存/使用时自动重加密为新密钥（见 CredentialService），
 * 全部迁移后即可移除旧密钥。密文格式：v2:<keyId>:<base64(iv)>:<base64(ciphertext+tag)>，
 * keyId 为密钥指纹（SHA-256 前 8 位十六进制，非密钥本身）；旧格式 v1:<iv>:<ct> 仍可解（逐个试当前+旧密钥）。
 * 未配置密钥时 fail-closed：加密/解密直接抛错，不再回退到任何内置已知密钥（那等于明文）。
 * 仅当显式 gitlee.credential.allow-dev-key=true（或 GF_CREDENTIAL_ALLOW_DEV_KEY=true）时，
 * 才用进程内随机临时密钥（重启即失效、不可持久化，仅本地演示）。
 */
@Component
public class CredentialCrypto {
    private static final Logger log=LoggerFactory.getLogger(CredentialCrypto.class);
    /** keyId -> key（含当前与旧密钥）；currentKeyId 为 null 表示未配置密钥 */
    private final Map<String,SecretKeySpec> keysById=new LinkedHashMap<>();
    private final String currentKeyId; private final boolean keyConfigured; private final boolean devKey;

    @Autowired
    public CredentialCrypto(@Value("${gitlee.credential.key:}") String configured,
                            @Value("${gitlee.credential.previous-keys:}") String previous,
                            @Value("${gitlee.credential.allow-dev-key:false}") boolean allowDevKey){
        String raw=firstNonBlank(configured,System.getenv("GF_CREDENTIAL_KEY"));
        String prev=firstNonBlank(previous,System.getenv("GF_CREDENTIAL_KEY_PREVIOUS"));
        boolean allowDev=allowDevKey||"true".equalsIgnoreCase(String.valueOf(System.getenv("GF_CREDENTIAL_ALLOW_DEV_KEY")));
        keyConfigured=raw!=null;
        if(keyConfigured){
            devKey=false;
            currentKeyId=register(raw);
        }else if(allowDev){
            devKey=true;
            log.warn("未设置 GF_CREDENTIAL_KEY 且已显式允许开发密钥：使用进程内随机临时密钥加密，重启后旧凭据不可解（仅本地演示）");
            byte[] rnd=new byte[32]; new SecureRandom().nextBytes(rnd);
            currentKeyId=registerBytes(rnd);
        }else{
            devKey=false; currentKeyId=null;
            log.warn("未设置 GF_CREDENTIAL_KEY 环境变量：凭据库加解密将拒绝执行（fail-closed），请设置后重启");
        }
        if(prev!=null){
            for(String p:prev.split(",")){
                String t=p.trim(); if(!t.isEmpty()) register(t);
            }
            log.info("凭据旧密钥已载入 {} 把（轮换期解密用，迁移完成后应移除）",Math.max(0,keysById.size()-1));
        }
    }
    /** 兼容旧构造（测试/单密钥）：等价于只配当前密钥、不允许开发密钥 */
    public CredentialCrypto(String configured){ this(configured,null,false); }

    private static String firstNonBlank(String a,String b){
        if(a!=null&&!a.isBlank()) return a.trim();
        if(b!=null&&!b.isBlank()) return b.trim();
        return null;
    }
    private String register(String raw){ return registerBytes(derive(raw)); }
    private String registerBytes(byte[] keyBytes){
        String id=keyIdOf(keyBytes);
        keysById.putIfAbsent(id,new SecretKeySpec(keyBytes,"AES"));
        return id;
    }
    /** 密钥指纹：只用于标识密文由哪把密钥加密，不泄露密钥 */
    static String keyIdOf(byte[] keyBytes){
        try{
            byte[] h=MessageDigest.getInstance("SHA-256").digest(keyBytes);
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<4;i++) sb.append(String.format("%02x",h[i]));
            return sb.toString();
        }catch(Exception e){ throw new IllegalStateException(e); }
    }
    public boolean isKeyConfigured(){return keyConfigured;}
    public boolean isDevKey(){return devKey;}
    public String currentKeyId(){return currentKeyId;}
    public int keyCount(){return keysById.size();}
    /** 密文是否已由当前密钥加密（false=待轮换迁移） */
    public boolean isCurrentKey(String cipher){
        if(cipher==null||currentKeyId==null) return false;
        String[] p=cipher.split(":",4);
        return p.length==4&&"v2".equals(p[0])&&currentKeyId.equals(p[1]);
    }
    static byte[] derive(String raw){
        try{ byte[] b=Base64.getDecoder().decode(raw); if(b.length==16||b.length==24||b.length==32) return b; }catch(Exception ignore){}
        try{ return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)); }
        catch(Exception e){ throw new IllegalStateException(e); }
    }
    public String encrypt(String plain){
        if(plain==null) return null;
        if(currentKeyId==null)
            throw new IllegalStateException("未配置凭据加密密钥（GF_CREDENTIAL_KEY），拒绝保存凭据；请设置环境变量后重启");
        try{
            byte[] iv=new byte[12]; new SecureRandom().nextBytes(iv);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,keysById.get(currentKeyId),new GCMParameterSpec(128,iv));
            byte[] ct=c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v2:"+currentKeyId+":"+Base64.getEncoder().encodeToString(iv)+":"+Base64.getEncoder().encodeToString(ct);
        }catch(IllegalStateException e){ throw e; }
        catch(Exception e){ throw new IllegalStateException("凭据加密失败",e); }
    }
    public String decrypt(String cipher){
        if(cipher==null||cipher.isBlank()) return null;
        if(keysById.isEmpty())
            throw new IllegalStateException("未配置凭据加密密钥（GF_CREDENTIAL_KEY），无法解密凭据");
        String[] p=cipher.split(":",4);
        try{
            if(p.length==4&&"v2".equals(p[0])){
                SecretKeySpec k=keysById.get(p[1]);
                if(k==null) throw new IllegalStateException("凭据由未知密钥加密（keyId="+p[1]+"），请把该旧密钥配置到 GF_CREDENTIAL_KEY_PREVIOUS 后重启");
                return decryptWith(k,p[2],p[3]);
            }
            if(p.length==3&&"v1".equals(p[0])){
                List<SecretKeySpec> ordered=new ArrayList<>();
                if(currentKeyId!=null&&keysById.containsKey(currentKeyId)) ordered.add(keysById.get(currentKeyId));
                for(Map.Entry<String,SecretKeySpec> e:keysById.entrySet())
                    if(!e.getKey().equals(currentKeyId)) ordered.add(e.getValue());
                Exception last=null;
                for(SecretKeySpec k:ordered){
                    try{ return decryptWith(k,p[1],p[2]); }catch(Exception e){ last=e; }
                }
                throw new IllegalStateException("凭据解密失败（密钥是否变更？旧密钥请配置 GF_CREDENTIAL_KEY_PREVIOUS）",last);
            }
            throw new IllegalArgumentException("密文格式不支持");
        }catch(IllegalStateException|IllegalArgumentException e){ throw e; }
        catch(Exception e){ throw new IllegalStateException("凭据解密失败（密钥是否变更？）",e); }
    }
    private static String decryptWith(SecretKeySpec key,String ivB64,String ctB64) throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.getDecoder().decode(ivB64)));
        return new String(c.doFinal(Base64.getDecoder().decode(ctB64)),StandardCharsets.UTF_8);
    }
    /** 脱敏预览：只露前 2 字符与长度，如 se****(len=42) */
    public static String mask(String plain){
        if(plain==null||plain.isEmpty()) return "(空)";
        String head=plain.length()<=2?"":plain.substring(0,2);
        return head+"****(len="+plain.length()+")";
    }
}

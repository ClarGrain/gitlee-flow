package org.gitlee.flow.core.service;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
/**
 * 凭据 AES-256-GCM 加解密。密钥来源（优先级）：配置 gitlee.credential.key > 环境变量 GF_CREDENTIAL_KEY。
 * 密钥可为 Base64 的 16/24/32 字节，或任意口令（SHA-256 派生为 256 位）。
 * 未配置时使用内置开发密钥并告警（仅本地演示；生产必须设置 GF_CREDENTIAL_KEY，且更换密钥后旧密文不可解）。
 * 密文格式：v1:<base64(iv)>:<base64(ciphertext+tag)>
 */
@Component
public class CredentialCrypto {
    private static final Logger log=LoggerFactory.getLogger(CredentialCrypto.class);
    private final SecretKeySpec key; private final boolean keyConfigured;
    public CredentialCrypto(@Value("${gitlee.credential.key:}") String configured){
        String raw=configured==null?"":configured.trim();
        if(raw.isEmpty()){ String env=System.getenv("GF_CREDENTIAL_KEY"); if(env!=null) raw=env.trim(); }
        keyConfigured=!raw.isEmpty();
        if(!keyConfigured){ log.warn("未设置 GF_CREDENTIAL_KEY 环境变量，凭据库使用内置开发密钥加密（仅本地演示，生产务必设置）"); raw="gitlee-flow-dev-only-key-change-me"; }
        key=new SecretKeySpec(derive(raw),"AES");
    }
    public boolean isKeyConfigured(){return keyConfigured;}
    static byte[] derive(String raw){
        try{ byte[] b=Base64.getDecoder().decode(raw); if(b.length==16||b.length==24||b.length==32) return b; }catch(Exception ignore){}
        try{ return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)); }
        catch(Exception e){ throw new IllegalStateException(e); }
    }
    public String encrypt(String plain){
        if(plain==null) return null;
        try{
            byte[] iv=new byte[12]; new SecureRandom().nextBytes(iv);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,iv));
            byte[] ct=c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v1:"+Base64.getEncoder().encodeToString(iv)+":"+Base64.getEncoder().encodeToString(ct);
        }catch(Exception e){ throw new IllegalStateException("凭据加密失败",e); }
    }
    public String decrypt(String cipher){
        if(cipher==null||cipher.isBlank()) return null;
        try{
            String[] p=cipher.split(":",3);
            if(p.length!=3||!"v1".equals(p[0])) throw new IllegalArgumentException("密文格式不支持");
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.getDecoder().decode(p[1])));
            return new String(c.doFinal(Base64.getDecoder().decode(p[2])),StandardCharsets.UTF_8);
        }catch(Exception e){ throw new IllegalStateException("凭据解密失败（密钥是否变更？）",e); }
    }
    /** 脱敏预览：只露前 2 字符与长度，如 se****(len=42) */
    public static String mask(String plain){
        if(plain==null||plain.isEmpty()) return "(空)";
        String head=plain.length()<=2?"":plain.substring(0,2);
        return head+"****(len="+plain.length()+")";
    }
}

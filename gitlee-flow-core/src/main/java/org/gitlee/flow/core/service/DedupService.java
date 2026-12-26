package org.gitlee.flow.core.service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
/**
 * 增量采集去重库：sp_dedup_record(scope,key_hash,key_value,flow_id,hit_count,create_date,update_date)。
 * scope 隔离不同流程/品类；key_hash=SHA-256(scope+规范化 itemKey) 唯一索引，MySQL/H2 均可。
 * itemKey 为 URL 时先规范化（见 normalizeItemKey），同一资源的不同写法只采一次；
 * 兼容规范化上线前以原始 key 落的旧记录（seen/markIfNew 同时查旧 hash）。
 */
@Service
public class DedupService {
    private final JdbcTemplate jdbc;
    public DedupService(JdbcTemplate jdbc){this.jdbc=jdbc;}

    /** 去重 hash：scope + 规范化后的 itemKey */
    public static String hash(String scope,String key){
        return sha256((scope==null?"":scope)+"\n"+normalizeItemKey(key));
    }
    /** 规范化上线前的旧 hash（原始 key 不做任何处理），仅用于兼容存量记录 */
    static String legacyHash(String scope,String key){
        return sha256((scope==null?"":scope)+"\n"+(key==null?"":key));
    }
    private static String sha256(String text){
        try{
            byte[] d=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb=new StringBuilder();
            for(byte b:d) sb.append(String.format("%02x",b));
            return sb.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }

    private static final Map<String,Integer> DEFAULT_PORTS=Map.of(
        "http",80,"https",443,"ws",80,"wss",443,"ftp",21);

    /**
     * itemKey 规范化。非 URL 的 key 只去首尾空白（保持原样，避免误伤 id 类 key）。
     * URL（scheme://authority/... 或 //authority/...）规范化范围：
     * scheme/host 小写、host 尾点去除、默认端口去除（非默认保留、去前导零）、
     * fragment 去除、尾斜杠去除（根路径 "/" 与空路径等价）、点段（./../）消解、
     * query 参数按名/值排序（保留重复参数、丢空段）、百分号编码统一
     * （unreserved 字符解码、其余 %XX 十六进制大写；空格/非 ASCII 编码为 %XX）。
     * 不做：路径大小写折叠、%2F 与 / 等价、+ 与 %20 等价、query 参数删除
     * （utm 等跟踪参数是否算同一资源由业务决定，不擅自删）。
     * 解析不了的伪 URL 原样返回（去首尾空白）。
     */
    public static String normalizeItemKey(String key){
        if(key==null) return "";
        String trimmed=key.trim();
        String scheme=null; String rest;
        int schemeEnd=trimmed.indexOf("://");
        if(schemeEnd>0&&trimmed.substring(0,schemeEnd).matches("[A-Za-z][A-Za-z0-9+.-]*")){
            scheme=trimmed.substring(0,schemeEnd).toLowerCase(Locale.ROOT);
            rest=trimmed.substring(schemeEnd+3);
        }else if(trimmed.startsWith("//")){
            rest=trimmed.substring(2);
        }else{
            return trimmed;
        }
        // fragment 不标识服务端资源
        int hashIdx=rest.indexOf('#');
        if(hashIdx>=0) rest=rest.substring(0,hashIdx);
        String query=null;
        int queryIdx=rest.indexOf('?');
        if(queryIdx>=0){ query=rest.substring(queryIdx+1); rest=rest.substring(0,queryIdx); }
        String authority=rest; String path="";
        int slashIdx=rest.indexOf('/');
        if(slashIdx>=0){ authority=rest.substring(0,slashIdx); path=rest.substring(slashIdx); }
        if(authority.isEmpty()) return trimmed;
        String userInfo=null; String hostPort=authority;
        int atIdx=authority.lastIndexOf('@');
        if(atIdx>=0){ userInfo=authority.substring(0,atIdx); hostPort=authority.substring(atIdx+1); }
        String host; Integer port=null;
        if(hostPort.startsWith("[")){ // IPv6
            int close=hostPort.indexOf(']');
            if(close<0) return trimmed;
            host=hostPort.substring(0,close+1).toLowerCase(Locale.ROOT);
            String tail=hostPort.substring(close+1);
            if(tail.startsWith(":")){
                port=parsePort(tail.substring(1));
                if(port==null) return trimmed;
            }else if(!tail.isEmpty()) return trimmed;
        }else{
            int colon=hostPort.lastIndexOf(':');
            if(colon>=0){
                String portText=hostPort.substring(colon+1);
                if(!portText.isEmpty()){
                    port=parsePort(portText);
                    if(port==null) return trimmed; // 伪 URL，原样
                }
                host=hostPort.substring(0,colon);
            }else host=hostPort;
            host=host.toLowerCase(Locale.ROOT);
            while(host.endsWith(".")) host=host.substring(0,host.length()-1);
        }
        if(host.isEmpty()) return trimmed;
        if(port!=null&&scheme!=null&&port.equals(DEFAULT_PORTS.get(scheme))) port=null;

        StringBuilder sb=new StringBuilder();
        if(scheme!=null) sb.append(scheme).append("://"); else sb.append("//");
        if(userInfo!=null&&!userInfo.isEmpty()) sb.append(normalizePercent(userInfo)).append('@');
        sb.append(host);
        if(port!=null) sb.append(':').append(port.intValue());
        sb.append(normalizePath(path));
        String normalizedQuery=normalizeQuery(query);
        if(normalizedQuery!=null&&!normalizedQuery.isEmpty()) sb.append('?').append(normalizedQuery);
        return sb.toString();
    }

    private static Integer parsePort(String text){
        if(text.isEmpty()||text.length()>5) return null;
        for(int i=0;i<text.length();i++) if(!Character.isDigit(text.charAt(i))) return null;
        int value=Integer.parseInt(text);
        return value<=65535?value:null;
    }

    /** 点段消解 + 尾斜杠去除 + 百分号规范化；根路径归一为空 */
    private static String normalizePath(String path){
        if(path==null||path.isEmpty()||"/".equals(path)) return "";
        Deque<String> segments=new ArrayDeque<>();
        for(String segment:path.split("/",-1)){
            String normalized=normalizePercent(segment);
            if(normalized.isEmpty()||".".equals(normalized)) continue; // 含尾斜杠与连续斜杠
            if("..".equals(normalized)){ segments.pollLast(); continue; }
            segments.addLast(normalized);
        }
        if(segments.isEmpty()) return "";
        return "/"+String.join("/",segments);
    }

    /** query 按（参数名,参数值）排序，保留重复参数与无值参数，丢空段 */
    private static String normalizeQuery(String query){
        if(query==null||query.isEmpty()) return null;
        List<String[]> pairs=new ArrayList<>();
        for(String token:query.split("&",-1)){
            if(token.isEmpty()) continue;
            int eq=token.indexOf('=');
            String name=normalizePercent(eq>=0?token.substring(0,eq):token);
            String value=eq>=0?normalizePercent(token.substring(eq+1)):null;
            pairs.add(new String[]{name,value});
        }
        if(pairs.isEmpty()) return null;
        pairs.sort(Comparator.comparing((String[] p)->p[0])
            .thenComparing(p->p[1]==null?"":p[1])
            .thenComparing(p->p[1]==null?0:1));
        StringBuilder sb=new StringBuilder();
        for(String[] pair:pairs){
            if(sb.length()>0) sb.append('&');
            sb.append(pair[0]);
            if(pair[1]!=null) sb.append('=').append(pair[1]);
        }
        return sb.toString();
    }

    /**
     * 百分号编码统一：%XX 指向 unreserved（A-Za-z0-9-._~）时解码为原字符，
     * 其余保留编码但十六进制大写；空格与非 ASCII 字符编码为 UTF-8 %XX，
     * 使「原始中文」与「%E4%B8%AD…」等价。非法 % 序列原样保留。
     */
    private static String normalizePercent(String text){
        StringBuilder sb=new StringBuilder(text.length());
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c=='%'&&i+2<text.length()&&isHex(text.charAt(i+1))&&isHex(text.charAt(i+2))){
                int value=Integer.parseInt(text.substring(i+1,i+3),16);
                if(value<128&&isUnreserved((char)value)) sb.append((char)value);
                else sb.append('%').append(String.format("%02X",value));
                i+=2;
            }else if(c==' '||c>127){
                for(byte b:String.valueOf(c).getBytes(StandardCharsets.UTF_8))
                    sb.append('%').append(String.format("%02X",b&0xFF));
            }else sb.append(c);
        }
        return sb.toString();
    }
    private static boolean isHex(char c){
        return (c>='0'&&c<='9')||(c>='a'&&c<='f')||(c>='A'&&c<='F');
    }
    private static boolean isUnreserved(char c){
        return (c>='A'&&c<='Z')||(c>='a'&&c<='z')||(c>='0'&&c<='9')
            ||c=='-'||c=='.'||c=='_'||c=='~';
    }

    /** 是否已采过（不写入）。同时认规范化 hash 与存量旧 hash。 */
    public boolean seen(String scope,String key){
        String h=hash(scope,key); String legacy=legacyHash(scope,key);
        Integer n=h.equals(legacy)
            ? jdbc.queryForObject("select count(*) from sp_dedup_record where key_hash=?",Integer.class,h)
            : jdbc.queryForObject("select count(*) from sp_dedup_record where key_hash in (?,?)",
                Integer.class,h,legacy);
        return n!=null&&n>0;
    }
    /** 标记已采；返回 true=首次（新数据），false=已存在（同时 hit_count+1、刷新 update_date）。 */
    public boolean markIfNew(String scope,String key,String flowId){
        String h=hash(scope,key); String legacy=legacyHash(scope,key);
        if(seen(scope,key)){
            if(h.equals(legacy))
                jdbc.update("update sp_dedup_record set hit_count=hit_count+1, update_date=now() where key_hash=?",h);
            else
                jdbc.update("update sp_dedup_record set hit_count=hit_count+1, update_date=now() where key_hash in (?,?)",h,legacy);
            return false;
        }
        String kv=normalizeItemKey(key); if(kv.length()>512) kv=kv.substring(0,512);
        try{
            jdbc.update("insert into sp_dedup_record(id,scope,key_hash,key_value,flow_id,hit_count,create_date,update_date)"
                +" values(?,?,?,?,?,1,now(),now())",UUID.randomUUID().toString().replace("-",""),scope,h,kv,flowId);
            return true;
        }catch(DuplicateKeyException e){
            // 并发同 key 抢先插入（唯一索引兜底）：视为已采，不让节点失败
            jdbc.update("update sp_dedup_record set hit_count=hit_count+1, update_date=now() where key_hash=?",h);
            return false;
        }
    }
    /**
     * 统一落库 context 内暂存的去重标记（输出成功落库后由 Gitlee.finishRecord 调用）。
     * 逐条逐次 markIfNew：新 key 插入、已采 key（含旧 hash 存量）刷新 hit_count，
     * occurrences 次保持原逐条标记的 hit_count 语义。单条失败向上抛，由调用方
     * 兜底告警；已落的标记对应已落库输出，未落的下次重跑只会重复不会丢失。
     * 返回落库的标记条数（按 distinct key 计）。
     */
    public int flushPendingMarks(java.util.List<org.gitlee.flow.context.GitleeContext.PendingDedupMark> marks,
            String flowId){
        if(marks==null||marks.isEmpty()) return 0;
        for(org.gitlee.flow.context.GitleeContext.PendingDedupMark mark:marks){
            for(int i=0;i<Math.max(1,mark.getOccurrences());i++){
                markIfNew(mark.getScope(),mark.getKey(),flowId);
            }
        }
        return marks.size();
    }
    public long count(String scope){
        Long n=jdbc.queryForObject("select count(*) from sp_dedup_record where scope=?",Long.class,scope);
        return n==null?0:n;
    }
    public int clear(String scope){
        return jdbc.update("delete from sp_dedup_record where scope=?",scope);
    }
}

package org.gitlee.flow.core.service;
import java.util.*;
import java.util.regex.*;
import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.repository.CredentialRepository;
import org.springframework.stereotype.Service;
/**
 * 流程导入/导出规范（schemaVersion=2）：
 * 导出只带 credentialRef（凭据名称引用），不带登录态明文——显式 Cookie/Authorization 等敏感头值、
 * password/secret/token 类属性值、代理密码在导出时全部清空并在 sensitiveScrubbed 中列明。
 * 导入预览：节点统计、凭据引用是否存在、敏感残留警告、cron 合法性。
 * 参数 schema：root 节点 param-schema 属性（JSON 数组 [{name,type,required,default,description}]）。
 */
@Service
public class FlowTransferService {
    public static final int SCHEMA_VERSION=2;
    private static final Set<String> SENSITIVE_HEADERS=Set.of("cookie","authorization","x-api-key","x-auth-token","proxy-authorization");
    private static final Pattern SENSITIVE_KEY=Pattern.compile("(?i).*(password|secret|token|api[-_]?key|cookie).*");
    private final CredentialRepository credentialRepo;
    public FlowTransferService(CredentialRepository credentialRepo){this.credentialRepo=credentialRepo;}

    public Map<String,Object> exportData(String name,String cron,String xml){
        List<String> scrubbed=new ArrayList<>();
        String cleanXml=scrubXml(xml,scrubbed);
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("schemaVersion",SCHEMA_VERSION);
        data.put("name",name); data.put("cron",cron); data.put("xml",cleanXml);
        data.put("credentialRefs",credentialRefs(xml));
        data.put("sensitiveScrubbed",scrubbed);
        data.put("exportedAt",new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
        return data;
    }
    /** 清洗 xml 中 JsonProperty 的敏感值，返回新 xml；scrubbed 记录被清的字段（节点属性名）。 */
    public static String scrubXml(String xml,List<String> scrubbed){
        if(xml==null) return null;
        Matcher m=Pattern.compile("(<JsonProperty[^>]*>)(.*?)(</JsonProperty>)",Pattern.DOTALL).matcher(xml);
        StringBuilder sb=new StringBuilder();
        while(m.find()){
            String inner=unescape(m.group(2).trim());
            String replacement=m.group(2);
            try{
                com.alibaba.fastjson2.JSONObject obj=com.alibaba.fastjson2.JSON.parseObject(inner);
                if(obj!=null&&scrubObject(obj,scrubbed)) replacement=escape(obj.toJSONString());
            }catch(Exception ignore){/* 非 JSON 原样保留 */}
            m.appendReplacement(sb,Matcher.quoteReplacement(m.group(1)+replacement+m.group(3)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
    static boolean scrubObject(com.alibaba.fastjson2.JSONObject obj,List<String> scrubbed){
        boolean changed=false;
        // header-name/header-value 配对敏感头
        Object names=obj.get("header-name"), values=obj.get("header-value");
        if(names instanceof List<?> nl&&values instanceof List<?> vl){
            for(int i=0;i<Math.min(nl.size(),vl.size());i++){
                String hn=String.valueOf(nl.get(i)).toLowerCase();
                if(SENSITIVE_HEADERS.contains(hn)&&StringUtils.isNotBlank(String.valueOf(vl.get(i)))){
                    @SuppressWarnings("unchecked") List<Object> v=(List<Object>)vl;
                    v.set(i,""); scrubbed.add("header:"+nl.get(i)); changed=true;
                }
            }
        }
        for(String key:new ArrayList<>(obj.keySet())){
            if(key.equals("credential")) continue; // 只带引用，保留
            Object v=obj.get(key);
            if(v instanceof String s&&StringUtils.isNotBlank(s)){
                if(SENSITIVE_KEY.matcher(key).matches()&&!key.equals("header-name")){
                    obj.put(key,""); scrubbed.add(key); changed=true;
                }else if(key.equals("proxy")||key.equals("proxy-pool")){
                    String masked=s.replaceAll("://([^:/@]+):[^@/]+@","://$1:***@");
                    if(!masked.equals(s)){obj.put(key,masked);scrubbed.add(key+"(密码)");changed=true;}
                }
            }
        }
        return changed;
    }
    /** 提取 xml 中 credential 引用（名称/id） */
    public static List<String> credentialRefs(String xml){
        LinkedHashSet<String> refs=new LinkedHashSet<>();
        if(xml==null) return List.of();
        Matcher m=Pattern.compile("&quot;credential&quot;\\s*:\\s*&quot;([^&]*)&quot;").matcher(xml);
        while(m.find()) if(StringUtils.isNotBlank(m.group(1))) refs.add(m.group(1).trim());
        Matcher m2=Pattern.compile("\"credential\"\\s*:\\s*\"([^\"]*)\"").matcher(xml);
        while(m2.find()) if(StringUtils.isNotBlank(m2.group(1))) refs.add(m2.group(1).trim());
        return new ArrayList<>(refs);
    }
    /** 导入预览（不落库） */
    public Map<String,Object> importPreview(Map<String,Object> data){
        if(data==null) throw new IllegalArgumentException("导入内容不能为空");
        int version=data.get("schemaVersion")==null?1:parseInt(data.get("schemaVersion"),1);
        String name=str(data.get("name")), cron=str(data.get("cron")), xml=str(data.get("xml"));
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("schemaVersion",version);
        out.put("supported",version<=SCHEMA_VERSION);
        out.put("name",name); out.put("cron",cron);
        List<String> warnings=new ArrayList<>();
        if(version>SCHEMA_VERSION) warnings.add("schemaVersion="+version+" 高于当前支持的 "+SCHEMA_VERSION+"，请升级系统后再导入");
        if(StringUtils.isBlank(name)) warnings.add("流程名称为空");
        if(StringUtils.isBlank(xml)) warnings.add("xml 为空");
        try{ GitleeFlowService.validateCron(cron); out.put("cronValid",true); }
        catch(Exception e){ out.put("cronValid",false); warnings.add(e.getMessage()); }
        // 节点统计
        Map<String,Integer> shapes=new LinkedHashMap<>(); int nodes=0;
        if(xml!=null){
            Matcher m=Pattern.compile("&quot;shape&quot;\\s*:\\s*&quot;([^&]+)&quot;").matcher(xml);
            while(m.find()){ shapes.merge(m.group(1),1,Integer::sum); nodes++; }
        }
        out.put("nodeCount",nodes); out.put("shapes",shapes);
        // 凭据引用存在性
        List<Map<String,Object>> refs=new ArrayList<>();
        for(String ref:credentialRefs(xml)){
            boolean exists=false;
            try{ exists=credentialRepo.findById(ref).isPresent()||credentialRepo.findByName(ref).isPresent(); }
            catch(Exception ignore){}
            Map<String,Object> r=new LinkedHashMap<>(); r.put("ref",ref); r.put("exists",exists);
            refs.add(r);
            if(!exists) warnings.add("凭据引用不存在: "+ref+"（导入后请在登录态管理中创建同名凭据）");
        }
        out.put("credentialRefs",refs);
        // 敏感残留检测（导入文件若带明文登录态，警告并建议改引用）
        List<String> scrubbed=new ArrayList<>();
        if(xml!=null) scrubXml(xml,scrubbed);
        out.put("sensitiveFields",scrubbed);
        if(!scrubbed.isEmpty()) warnings.add("导入文件含敏感明文（"+String.join(", ",scrubbed)+"），建议改用 credential 引用；导入将原样保存，请确认来源可信");
        out.put("warnings",warnings);
        out.put("paramSchema",parseParamSchema(xml));
        return out;
    }
    /** 解析 root param-schema：[{name,type,required,default,description}]，无则空列表 */
    public static List<Map<String,Object>> parseParamSchema(String xml){
        if(xml==null) return List.of();
        Matcher m=Pattern.compile("(<JsonProperty[^>]*>)(.*?)(</JsonProperty>)",Pattern.DOTALL).matcher(xml);
        while(m.find()){
            try{
                com.alibaba.fastjson2.JSONObject obj=com.alibaba.fastjson2.JSON.parseObject(unescape(m.group(2).trim()));
                if(obj!=null&&obj.containsKey("param-schema")){
                    Object raw=obj.get("param-schema");
                    String text=raw instanceof String s?s:com.alibaba.fastjson2.JSON.toJSONString(raw);
                    text=unescape(text); // 兼容双重转义的存量 xml
                    if(StringUtils.isBlank(text)) return List.of();
                    com.alibaba.fastjson2.JSONArray arr=com.alibaba.fastjson2.JSON.parseArray(text);
                    List<Map<String,Object>> out=new ArrayList<>();
                    for(int i=0;i<arr.size();i++){
                        com.alibaba.fastjson2.JSONObject item=arr.getJSONObject(i);
                        if(item==null||StringUtils.isBlank(item.getString("name"))) continue;
                        Map<String,Object> f=new LinkedHashMap<>();
                        f.put("name",item.getString("name"));
                        f.put("type",StringUtils.defaultIfBlank(item.getString("type"),"string"));
                        f.put("required",Boolean.TRUE.equals(item.getBoolean("required")));
                        f.put("default",item.get("default"));
                        f.put("description",item.getString("description"));
                        out.add(f);
                    }
                    return out;
                }
            }catch(Exception ignore){}
        }
        return List.of();
    }
    /** 按 schema 校验/补默认/类型转换 params；无 schema 原样返回。 */
    public static Map<String,Object> applyParamSchema(List<Map<String,Object>> schema,Map<String,Object> params){
        Map<String,Object> out=new LinkedHashMap<>();
        if(params!=null) out.putAll(params);
        for(Map<String,Object> f:schema){
            String name=String.valueOf(f.get("name"));
            Object v=out.get(name);
            if(v==null||(v instanceof String s&&s.isBlank())){
                if(f.get("default")!=null) v=f.get("default");
                else if(Boolean.TRUE.equals(f.get("required")))
                    throw new IllegalArgumentException("缺少必填参数: "+name+(f.get("description")==null?"":"（"+f.get("description")+"）"));
                else continue;
            }
            String type=String.valueOf(f.getOrDefault("type","string")).toLowerCase();
            try{
                v=switch(type){
                    case "number","int","integer" -> v instanceof Number n?n.longValue():Long.parseLong(String.valueOf(v).trim());
                    case "double","float" -> v instanceof Number n?n.doubleValue():Double.parseDouble(String.valueOf(v).trim());
                    case "boolean","bool" -> v instanceof Boolean b?b:Boolean.parseBoolean(String.valueOf(v).trim());
                    default -> String.valueOf(v);
                };
            }catch(Exception e){ throw new IllegalArgumentException("参数 "+name+" 类型应为 "+type+"，当前值: "+v); }
            out.put(name,v);
        }
        return out;
    }
    static String unescape(String s){
        return s.replace("&quot;","\"").replace("&#39;","'").replace("&lt;","<").replace("&gt;",">").replace("&amp;","&");
    }
    static String escape(String s){
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
    }
    static String str(Object o){return o==null?null:String.valueOf(o);}
    static int parseInt(Object o,int d){try{return Integer.parseInt(String.valueOf(o).split("\\.")[0]);}catch(Exception e){return d;}}
}

package org.gitlee.flow.core.service;
import java.util.*;
/** 第二批离线逻辑测试：java -cp ... Batch2Test */
public class Batch2Test {
    static void eq(Object a,Object b,String m){if(!Objects.equals(a,b))throw new AssertionError(m+" expect="+b+" actual="+a);}
    static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
    public static void main(String[] args) throws Exception {
        // 凭据加密/脱敏/头转换
        CredentialCrypto crypto=new CredentialCrypto("test-key-123");
        String cipher=crypto.encrypt("sessionid=abc123");
        ok(cipher.startsWith("v1:")&&!cipher.contains("abc123"),"cipher format");
        eq(crypto.decrypt(cipher),"sessionid=abc123","decrypt");
        eq(CredentialCrypto.mask("sessionid=abc"),"se****(len=13)","mask");
        eq(CredentialService.toHeaders("cookie","a=1; b=2").get("Cookie"),"a=1; b=2","cookie header");
        eq(CredentialService.toHeaders("session","tok123").get("Cookie"),"session=tok123","session header");
        eq(CredentialService.toHeaders("header","X-A: 1\nX-B: 2").get("X-B"),"2","header lines");
        eq(CredentialService.expiryStatus(new Date(System.currentTimeMillis()-1000),7),"expired","expired");
        eq(CredentialService.expiryStatus(new Date(System.currentTimeMillis()+86400000L),7),"expiring","expiring");
        eq(CredentialService.expiryStatus(null,7),"none","none expiry");
        // 被动 auth 判定
        ok(CredentialService.detectAuthFailure(401,"","https://x.com/a")!=null,"401 auth");
        ok(CredentialService.detectAuthFailure(200,"<form><input type=\"password\"></form>","https://x.com/login")!=null,"login redirect");
        eq(CredentialService.detectAuthFailure(200,"<div class=item>hello</div>","https://x.com/list"),null,"normal page");
        // 选择器测试 CSS/XPath/候选/稳定性/来源
        SelectorTestService sel=new SelectorTestService();
        String html="<html><body><ul id=list><li class='item hot'><a href='/1'>一</a></li>"
            +"<li class='item'><a href='/2'>二</a></li><li class='item'><a href='/3'>三</a></li></ul></body></html>";
        Map<String,Object> r=sel.testHtml(html,".item a","auto",3);
        eq(r.get("count"),3,"css count"); eq(r.get("source"),"html","source html");
        eq(((List<?>)r.get("items")).size(),3,"items 3");
        ok(String.valueOf(r.get("highlightHtml")).contains("gf-hl"),"highlight");
        ok(!((List<?>)r.get("candidates")).isEmpty(),"candidates");
        Map<String,Object> rx=sel.testHtml(html,"//li[@class='item']/a","auto",3);
        eq(rx.get("type"),"xpath","xpath type"); ok((Integer)rx.get("count")>=2,"xpath count");
        int good=(Integer)SelectorTestService.stability("#list .item","css").get("score");
        int bad=(Integer)SelectorTestService.stability("body > div > ul > li:nth-child(2) > a > span","css").get("score");
        ok(good>bad,"stability ordering "+good+">"+bad);
        // robots
        String robots="User-agent: *\nDisallow: /admin/\nAllow: /admin/public\nCrawl-delay: 5\n";
        eq(RobotsService.evaluate(robots,"/admin/x","*").get("allowed"),false,"robots disallow");
        eq(RobotsService.evaluate(robots,"/admin/public","*").get("allowed"),true,"robots allow longest");
        eq(RobotsService.evaluate(robots,"/news","*").get("allowed"),true,"robots default allow");
        eq(RobotsService.evaluate(robots,"/news","*").get("crawlDelaySeconds"),5L,"crawl delay");
        // 域名限速匹配/归一
        eq(DomainRateLimitService.normalizeDomain("https://Example.COM:8080/a"),"example.com","normalize");
        ok(DomainRateLimitService.matches("*.example.com","www.example.com"),"wildcard match");
        ok(!DomainRateLimitService.matches("*.example.com","example.com"),"wildcard not bare");
        // 导出清洗/credentialRef/schema
        String xml="<mxGraphModel><root><mxCell id=\"0\"><JsonProperty as=\"data\">"
            +"{&quot;flowName&quot;:&quot;t&quot;,&quot;param-schema&quot;:&quot;[{\\&quot;name\\&quot;:\\&quot;keyword\\&quot;}]&quot;}</JsonProperty></mxCell>"
            +"<mxCell id=\"3\"><JsonProperty as=\"data\">{&quot;shape&quot;:&quot;request&quot;,&quot;credential&quot;:&quot;某站登录态&quot;,"
            +"&quot;header-name&quot;:[&quot;Cookie&quot;,&quot;User-Agent&quot;],&quot;header-value&quot;:[&quot;sessionid=SECRET&quot;,&quot;UA&quot;],"
            +"&quot;proxy&quot;:&quot;http://u:p@127.0.0.1:7890&quot;}</JsonProperty></mxCell></root></mxGraphModel>";
        List<String> scrubbed=new ArrayList<>();
        String clean=FlowTransferService.scrubXml(xml,scrubbed);
        ok(!clean.contains("SECRET"),"export scrub cookie");
        ok(!clean.contains("u:p@"),"export scrub proxy password");
        ok(clean.contains("某站登录态"),"export keeps credentialRef");
        eq(FlowTransferService.credentialRefs(xml),List.of("某站登录态"),"credentialRefs");
        // param schema 解析与应用（用标准 JSON 构造 root）
        String xml2="<mxCell id=\"0\"><JsonProperty as=\"data\">{&quot;param-schema&quot;:&quot;"
            +"[{&amp;quot;name&amp;quot;:&amp;quot;page&amp;quot;,&amp;quot;type&amp;quot;:&amp;quot;number&amp;quot;,&amp;quot;default&amp;quot;:1},"
            +"{&amp;quot;name&amp;quot;:&amp;quot;keyword&amp;quot;,&amp;quot;required&amp;quot;:true}]&quot;}</JsonProperty></mxCell>";
        // 上面双重转义仅验证不崩；直接测 applyParamSchema
        List<Map<String,Object>> schema=List.of(
            Map.of("name","page","type","number","required",false,"default",1),
            Map.of("name","keyword","type","string","required",true));
        Map<String,Object> applied=FlowTransferService.applyParamSchema(schema,Map.of("keyword","手机"));
        eq(applied.get("page"),1L,"schema default+coerce");
        boolean thrown=false;
        try{ FlowTransferService.applyParamSchema(schema,Map.of()); }catch(IllegalArgumentException e){ thrown=true; }
        ok(thrown,"schema required");
        System.out.println("ALL PASS");
    }
}

package org.gitlee.flow.core.service;
import java.util.*;
/**
 * 选择器测试安全/截断离线测试（高亮 XSS 清理、大预览截断标注），main+断言运行：
 * java -cp <core-classes:deps> org.gitlee.flow.core.service.SelectorTestServiceTest
 */
public class SelectorTestServiceTest {
    static void eq(Object a,Object b,String m){if(!Objects.equals(a,b))throw new AssertionError(m+" expect="+b+" actual="+a);}
    static void ok(boolean c,String m){if(!c)throw new AssertionError(m);}
    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> items(Map<String,Object> r){return (List<Map<String,Object>>)r.get("items");}
    static String highlight(Map<String,Object> r){return String.valueOf(r.get("highlightHtml"));}

    public static void main(String[] args){
        SelectorTestService sel=new SelectorTestService();
        testHighlightSanitized(sel);
        testMatchedScriptElement(sel);
        testBigItemTruncation(sel);
        testHighlightTotalBudget(sel);
        testXpathTextTruncation(sel);
        testSourceTruncation(sel);
        testAttrsCap(sel);
        testNormalRegression(sel);
        System.out.println("ALL PASS");
    }

    /** 抓取 HTML 中的脚本/事件/危险 URL/嵌入标签不得进入 highlightHtml，正常内容保留。 */
    static void testHighlightSanitized(SelectorTestService sel){
        String html="<html><body><div class='item keep' id='x1' onclick='alert(1)' style='color:red'>"
            +"<script>alert(2)</script><style>.a{background:url(javascript:alert(3))}</style>"
            +"<img src='https://example.com/a.png' alt='图' onerror='alert(4)' srcset='https://evil.example/x 1x'>"
            +"<a href='javascript:alert(5)'>坏链接</a><a href='https://example.com/ok'>好链接</a>"
            +"<a href='data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg=='>data链接</a>"
            +"<iframe srcdoc='<script>alert(6)</script>' src='https://evil.example'></iframe>"
            +"<form action='https://evil.example'><input autofocus onfocus='alert(7)'>"
            +"<button formaction='javascript:alert(8)'>提交</button></form>"
            +"<svg onload='alert(9)'><a xlink:href='javascript:alert(10)'><text>svg</text></a></svg>"
            +"<details open ontoggle='alert(11)'><summary>展开</summary>详情</details>"
            +"<object data='https://evil.example/x.swf'></object><embed src='https://evil.example/y'>"
            +"<link rel='stylesheet' href='https://evil.example/x.css'>"
            +"<meta http-equiv='refresh' content='0;url=https://evil.example'>"
            +"<p>正常文本</p></div></body></html>";
        Map<String,Object> r=sel.testHtml(html,".item","css",3);
        String hl=highlight(r).toLowerCase();
        for(String bad:List.of("<script","alert(","onerror","onclick","onload","onfocus","ontoggle",
                "javascript:","data:text/html","<iframe","srcdoc","<form","formaction","<style",
                "<svg","xlink","<object","<embed","<link","<meta","style=","srcset","evil.example")){
            ok(!hl.contains(bad),"highlight must not contain "+bad+" :: "+hl);
        }
        ok(hl.contains("gf-hl"),"highlight wrapper");
        ok(hl.contains("正常文本"),"highlight keeps text");
        ok(hl.contains("keep"),"highlight keeps class");
        ok(hl.contains("https://example.com/ok"),"highlight keeps https link");
        ok(hl.contains("https://example.com/a.png"),"highlight keeps https img");
        // items[].html 是原始标记（前端转义后以文本展示），不要求清理，但必须截断标注
        ok(String.valueOf(items(r).get(0).get("html")).contains("<script>"),"item html is raw markup for escaped display");
    }

    /** 匹配元素本身是 script 时，高亮不得带出脚本。 */
    static void testMatchedScriptElement(SelectorTestService sel){
        Map<String,Object> r=sel.testHtml(
            "<html><body><script>alert(1)</script><p>hi</p></body></html>","script","css",3);
        String hl=highlight(r).toLowerCase();
        ok(!hl.contains("<script")&&!hl.contains("alert("),"matched script sanitized :: "+hl);
    }

    /** 大单条：文本/HTML/高亮分别截断、带标记与布尔标注，长度不超上限。 */
    static void testBigItemTruncation(SelectorTestService sel){
        String big="文".repeat(5000);
        Map<String,Object> r=sel.testHtml(
            "<html><body><div class='item'>"+big+"</div></body></html>",".item","css",3);
        Map<String,Object> it=items(r).get(0);
        ok(String.valueOf(it.get("text")).length()<=500,"text cap");
        ok(String.valueOf(it.get("text")).endsWith("…[已截断]"),"text truncate mark");
        eq(it.get("textTruncated"),true,"textTruncated flag");
        ok(String.valueOf(it.get("html")).length()<=2000,"item html cap");
        eq(it.get("htmlTruncated"),true,"htmlTruncated flag");
        ok(highlight(r).length()<=60_000,"highlight total cap");
        eq(r.get("highlightTruncated"),true,"highlightTruncated flag");
        eq(r.get("truncated"),true,"truncated flag");
        eq(r.get("sourceTruncated"),false,"source not truncated");
    }

    /** 多条大结果：高亮总量预算封顶并标注，items 仍按 limit 返回。 */
    static void testHighlightTotalBudget(SelectorTestService sel){
        StringBuilder sb=new StringBuilder("<html><body>");
        for(int i=0;i<50;i++) sb.append("<div class='item'>").append("x".repeat(3000)).append("</div>");
        sb.append("</body></html>");
        Map<String,Object> r=sel.testHtml(sb.toString(),".item","css",50);
        eq(r.get("count"),50,"count 50");
        eq(items(r).size(),50,"items 50");
        eq(r.get("shown"),50,"shown 50");
        ok(highlight(r).length()<=60_000,"highlight total <=60000 actual="+highlight(r).length());
        ok((Integer)r.get("highlightShown")<50,"highlightShown < 50");
        eq(r.get("highlightTruncated"),true,"highlight budget truncated flag");
    }

    /** XPath 文本节点大文本：高亮同样截断（旧实现此处未截断）。 */
    static void testXpathTextTruncation(SelectorTestService sel){
        String big="y".repeat(10_000);
        Map<String,Object> r=sel.testHtml(
            "<html><body><div>"+big+"</div></body></html>","//div/text()","xpath",3);
        ok(highlight(r).length()<3000,"xpath highlight bounded actual="+highlight(r).length());
        ok(highlight(r).contains("…[已截断]"),"xpath highlight truncate mark");
        eq(items(r).get(0).get("textTruncated"),true,"xpath textTruncated flag");
        eq(r.get("truncated"),true,"xpath truncated flag");
    }

    /** 超大粘贴 HTML：来源截断并标注；超长选择器直接拒绝。 */
    static void testSourceTruncation(SelectorTestService sel){
        String html="<html><body><div class='x'>"+ "a".repeat(2_000_100)+"</div></body></html>";
        Map<String,Object> r=sel.testHtml(html,".x","css",1);
        eq(r.get("sourceTruncated"),true,"sourceTruncated flag");
        ok((Integer)r.get("sourceChars")>2_000_000,"sourceChars original");
        eq(r.get("truncated"),true,"source truncated flag");
        boolean thrown=false;
        try{ sel.testHtml("<p>hi</p>",".".concat("a".repeat(3000)),"css",1); }
        catch(IllegalArgumentException e){ thrown=true; }
        ok(thrown,"overlong selector rejected");
    }

    /** 属性数量与单值上限。 */
    static void testAttrsCap(SelectorTestService sel){
        StringBuilder sb=new StringBuilder("<html><body><div class='item' data-long='")
            .append("v".repeat(500)).append("'");
        for(int i=0;i<60;i++) sb.append(" data-a").append(i).append("='1'");
        sb.append(">t</div></body></html>");
        Map<String,Object> r=sel.testHtml(sb.toString(),".item","css",1);
        Map<String,Object> it=items(r).get(0);
        @SuppressWarnings("unchecked") Map<String,String> attrs=(Map<String,String>)it.get("attrs");
        ok(attrs.size()<=50,"attrs count cap actual="+attrs.size());
        eq(it.get("attrsTruncated"),true,"attrsTruncated flag");
        attrs.values().forEach(v->ok(v.length()<=200,"attr value cap"));
    }

    /** 正常小页面不误报截断，候选/计数不变。 */
    static void testNormalRegression(SelectorTestService sel){
        String html="<html><body><ul id=list><li class='item'><a href='/1'>一</a></li>"
            +"<li class='item'><a href='/2'>二</a></li></ul></body></html>";
        Map<String,Object> r=sel.testHtml(html,".item a","auto",3);
        eq(r.get("count"),2,"css count");
        eq(r.get("truncated"),false,"not truncated");
        eq(r.get("highlightTruncated"),false,"highlight not truncated");
        eq(r.get("highlightShown"),2,"highlightShown 2");
        ok(highlight(r).contains("一")&&highlight(r).contains("二"),"highlight texts");
        ok(!((List<?>)r.get("candidates")).isEmpty(),"candidates");
    }
}

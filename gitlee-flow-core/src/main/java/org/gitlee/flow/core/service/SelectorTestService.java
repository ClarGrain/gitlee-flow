package org.gitlee.flow.core.service;
import java.io.StringWriter;
import java.util.*;
import java.util.regex.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.apache.commons.lang3.StringUtils;
import org.jsoup.*;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;
/**
 * 选择器测试：输入 URL（服务端抓取）或粘贴 HTML + CSS/XPath 选择器，
 * 返回匹配数量、前 N 条文本/HTML 预览、高亮片段、候选选择器建议与稳定性评分。
 */
@Service
public class SelectorTestService {
    public Map<String,Object> test(String url,String html,String selector,String type,int limit){
        if(StringUtils.isBlank(selector)) throw new IllegalArgumentException("选择器不能为空");
        int n=Math.min(50,Math.max(1,limit<=0?10:limit));
        String source; int status=0; String finalUrl=url;
        if(StringUtils.isNotBlank(html)){ source=html; }
        else if(StringUtils.isNotBlank(url)){
            try{
                Connection.Response r=Jsoup.connect(url.trim()).timeout(10000)
                    .ignoreContentType(true).ignoreHttpErrors(true)
                    .userAgent("Mozilla/5.0 (compatible; GitleeFlow/1.0 selector-test)").execute();
                status=r.statusCode(); source=r.body(); finalUrl=r.url().toString();
            }catch(Exception e){ throw new IllegalArgumentException("抓取 URL 失败: "+e.getMessage()); }
        }else throw new IllegalArgumentException("URL 与 HTML 至少填一个");
        Document doc=Jsoup.parse(source,StringUtils.defaultString(finalUrl));
        String sel=selector.trim();
        String kind=StringUtils.defaultIfBlank(type,"auto").toLowerCase();
        if(kind.equals("auto")) kind=(sel.startsWith("/")||sel.startsWith("("))?"xpath":"css";
        List<Element> matched=new ArrayList<>(); List<String> xpathTexts=new ArrayList<>();
        if(kind.equals("xpath")){
            matched=xpathElements(doc,sel,xpathTexts);
        }else{
            try{ matched=new ArrayList<>(doc.select(sel)); }
            catch(Exception e){ throw new IllegalArgumentException("CSS 选择器不合法: "+e.getMessage()); }
        }
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("type",kind); out.put("selector",sel); out.put("status",status); out.put("finalUrl",finalUrl);
        boolean fromHtml=StringUtils.isNotBlank(html);
        out.put("source",fromHtml?"html":"url");
        out.put("sourceLabel",fromHtml?"粘贴 HTML":"URL 抓取"+(status>0?"（HTTP "+status+"）":""));
        out.put("count",kind.equals("xpath")&&matched.isEmpty()?xpathTexts.size():matched.size());
        List<Map<String,Object>> items=new ArrayList<>();
        StringBuilder highlight=new StringBuilder();
        int total=matched.isEmpty()?xpathTexts.size():matched.size();
        for(int i=0;i<Math.min(n,total);i++){
            Map<String,Object> item=new LinkedHashMap<>(); item.put("index",i+1);
            if(!matched.isEmpty()){
                Element e=matched.get(i);
                item.put("tag",e.tagName());
                item.put("text",truncate(e.text(),500));
                item.put("html",truncate(e.outerHtml(),2000));
                Map<String,String> attrs=new LinkedHashMap<>();
                e.attributes().forEach(a->attrs.put(a.getKey(),truncate(a.getValue(),200)));
                item.put("attrs",attrs);
                highlight.append("<div class=\"gf-hl\" data-i=\"").append(i+1).append("\">")
                    .append(truncate(e.outerHtml(),4000)).append("</div>");
            }else{
                item.put("tag","(text)"); item.put("text",truncate(xpathTexts.get(i),500)); item.put("html","");
                highlight.append("<div class=\"gf-hl\">").append(escape(xpathTexts.get(i))).append("</div>");
            }
            items.add(item);
        }
        out.put("items",items);
        out.put("highlightHtml",highlight.toString());
        out.put("stability",stability(sel,kind));
        out.put("candidates",matched.isEmpty()?List.of():candidates(doc,matched.get(0)));
        return out;
    }
    /** XPath 经 W3CDom+JDK XPath 求值；元素节点回映射为 jsoup Element（按文档序+标签+文本近似匹配，失败则只回文本）。 */
    static List<Element> xpathElements(Document doc,String xpath,List<String> textsOut){
        List<Element> result=new ArrayList<>();
        try{
            org.w3c.dom.Document w3c=new org.jsoup.helper.W3CDom().namespaceAware(false).fromJsoup(doc);
            javax.xml.xpath.XPath xp=javax.xml.xpath.XPathFactory.newInstance().newXPath();
            Object nodes=xp.evaluate(xpath,w3c,javax.xml.xpath.XPathConstants.NODESET);
            if(nodes instanceof org.w3c.dom.NodeList list){
                for(int i=0;i<list.getLength();i++){
                    org.w3c.dom.Node node=list.item(i);
                    if(node.getNodeType()==org.w3c.dom.Node.ELEMENT_NODE){
                        Element e=Jsoup.parseBodyFragment(serialize(node)).body().children().first();
                        if(e!=null) result.add(e); else textsOut.add(node.getTextContent());
                    }else{
                        textsOut.add(StringUtils.defaultString(node.getNodeValue()));
                    }
                }
            }else if(nodes!=null){ textsOut.add(String.valueOf(nodes)); }
        }catch(IllegalArgumentException e){ throw e; }
        catch(Exception e){ throw new IllegalArgumentException("XPath 不合法或求值失败: "+e.getMessage()); }
        return result;
    }
    static String serialize(org.w3c.dom.Node node){
        try{
            Transformer t=TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,"yes");
            t.setOutputProperty(OutputKeys.METHOD,"html");
            StringWriter w=new StringWriter(); t.transform(new DOMSource(node),new StreamResult(w));
            return w.toString();
        }catch(Exception e){ return "<div>"+escape(node.getTextContent())+"</div>"; }
    }
    /** 候选选择器：id / class 组合 / 属性 / 祖先限定 / nth-of-type 路径 / XPath，各带匹配数与稳定性分。 */
    static List<Map<String,Object>> candidates(Document doc,Element e){
        LinkedHashMap<String,String> cand=new LinkedHashMap<>(); // selector -> kind
        String tag=e.tagName();
        if(StringUtils.isNotBlank(e.id())) cand.put("#"+cssEscape(e.id()),"css");
        List<String> classes=new ArrayList<>(e.classNames());
        if(!classes.isEmpty()){
            cand.put(tag+"."+String.join(".",classes.stream().map(SelectorTestService::cssEscape).toList()),"css");
            cand.put("."+cssEscape(classes.get(0)),"css");
        }
        for(String attr:List.of("data-id","data-testid","name","href","title")){
            if(e.hasAttr(attr)&&StringUtils.isNotBlank(e.attr(attr))&&e.attr(attr).length()<80)
                cand.put(tag+"["+attr+"='"+e.attr(attr).replace("'","\\'")+"']","css");
        }
        Element parent=e.parent();
        if(parent!=null&&StringUtils.isNotBlank(parent.id()))
            cand.put("#"+cssEscape(parent.id())+" "+tag+(!classes.isEmpty()?"."+cssEscape(classes.get(0)):""),"css");
        cand.put(nthPath(e),"css");
        if(StringUtils.isNotBlank(e.id())) cand.put("//"+tag+"[@id='"+e.id()+"']","xpath");
        if(!classes.isEmpty()) cand.put("//"+tag+"[contains(@class,'"+classes.get(0)+"')]","xpath");
        List<Map<String,Object>> out=new ArrayList<>();
        for(Map.Entry<String,String> en:cand.entrySet()){
            int count;
            try{
                if(en.getValue().equals("xpath")){ List<String> t=new ArrayList<>(); count=xpathElements(doc,en.getKey(),t).size()+t.size(); }
                else count=doc.select(en.getKey()).size();
            }catch(Exception ex){ continue; }
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("selector",en.getKey()); m.put("type",en.getValue()); m.put("count",count);
            m.put("score",stability(en.getKey(),en.getValue()).get("score"));
            out.add(m);
        }
        out.sort((a,b)->{
            int ca=(Integer)a.get("count"),cb=(Integer)b.get("count");
            int sa=(Integer)a.get("score"),sb=(Integer)b.get("score");
            // 唯一命中优先，其次稳定性高
            int ua=ca==1?0:1, ub=cb==1?0:1;
            if(ua!=ub) return ua-ub;
            return sb-sa;
        });
        return out;
    }
    static String nthPath(Element e){
        List<String> parts=new ArrayList<>();
        Element cur=e;
        while(cur!=null&&!cur.tagName().equals("body")&&!cur.tagName().equals("html")&&parts.size()<5){
            if(StringUtils.isNotBlank(cur.id())){ parts.add(0,"#"+cssEscape(cur.id())); break; }
            int idx=1; Element sib=cur.previousElementSibling();
            while(sib!=null){ if(sib.tagName().equals(cur.tagName())) idx++; sib=sib.previousElementSibling(); }
            parts.add(0,cur.tagName()+":nth-of-type("+idx+")");
            cur=cur.parent();
        }
        return String.join(" > ",parts);
    }
    static String cssEscape(String s){return s.replaceAll("([^a-zA-Z0-9_-])","\\\\$1");}
    /**
     * 稳定性评分 0-100：id/语义属性加分，深层级、nth-child、通配、过长减分。附中文提示。
     */
    public static Map<String,Object> stability(String selector,String kind){
        int score=70; List<String> hints=new ArrayList<>();
        String s=selector;
        if(s.contains("#")||s.contains("@id")){score+=25;hints.add("含 id，稳定性高");}
        if(Pattern.compile("\\[data-[a-z-]+").matcher(s).find()){score+=15;hints.add("含 data-* 语义属性，稳定");}
        long classCount=s.chars().filter(ch->ch=='.').count();
        if(classCount>=1&&classCount<=3){score+=8;hints.add("含 class 限定");}
        if(classCount>4){score-=10;hints.add("class 过多，页面改版易失效");}
        long depth=s.chars().filter(ch->ch=='>').count()+s.split("\\s+").length-1;
        if(kind.equals("xpath")) depth=s.split("/").length-1;
        if(depth>4){score-=(int)(depth-4)*6;hints.add("层级深度 "+depth+" 较深，建议缩短到 id/class 锚点");}
        else if(depth<=2) hints.add("层级较浅");
        if(s.contains("nth-child")||s.contains("nth-of-type")||Pattern.compile("\\[\\d+\\]").matcher(s).find()){
            score-=20;hints.add("含位置序号（nth/下标），列表增删时易错位");}
        if(s.contains("*")){score-=8;hints.add("含通配符，匹配范围偏宽");}
        if(s.length()>120){score-=10;hints.add("选择器过长");}
        score=Math.max(0,Math.min(100,score));
        Map<String,Object> m=new LinkedHashMap<>();
        m.put("score",score);
        m.put("grade",score>=85?"高":score>=65?"中":"低");
        m.put("hints",hints);
        return m;
    }
    static String truncate(String s,int max){
        if(s==null) return "";
        return s.length()<=max?s:s.substring(0,max)+"…";
    }
    static String escape(String s){
        return StringUtils.defaultString(s).replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }
    /** 供测试：对 HTML 字符串直接测（不抓取） */
    public Map<String,Object> testHtml(String html,String selector,String type,int limit){
        return test(null,html,selector,type,limit);
    }
    // 保留 Elements 引用避免未用导入警告（doc.select 返回 Elements）
    @SuppressWarnings("unused") private Elements unused;
}

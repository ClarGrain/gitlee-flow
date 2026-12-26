package org.gitlee.flow.core.render;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.gitlee.flow.io.GitleeResponse;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import com.alibaba.fastjson2.JSON;
/** 渲染结果包装成与请求节点一致的 resp 变量，后续提取表达式无需改。 */
public class RenderedResponse implements GitleeResponse {
    private final RenderResult result; private String charset="UTF-8";
    public RenderedResponse(RenderResult r){this.result=r;}
    public int getStatusCode(){return result.statusCode;}
    public String getHtml(){return result.html;}
    public Object getJson(){return JSON.parse(getHtml());}
    public Document getDocument(){return Jsoup.parse(getHtml(),result.finalUrl==null?"":result.finalUrl);}
    public Map<String,String> getCookies(){return Map.of();}
    public Map<String,String> getHeaders(){return result.headers;}
    public byte[] getBytes(){return getHtml().getBytes(StandardCharsets.UTF_8);}
    public String getContentType(){return result.headers.getOrDefault("Content-Type","text/html");}
    public void setCharset(String charset){this.charset=charset;}
    public String getDriver(){return result.driver;}
    public String getFinalUrl(){return result.finalUrl;}
}

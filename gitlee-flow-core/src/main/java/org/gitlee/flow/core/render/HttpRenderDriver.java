package org.gitlee.flow.core.render;
import java.nio.file.*;
import org.apache.commons.lang3.StringUtils;
import org.jsoup.*;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Component;
/**
 * 静态渲染兜底驱动：jsoup 抓取 + waitForSelector 轮询重抓。
 * 不执行 JS；file: 本地页可直接读（便于离线验证节点链路）。真 JS 渲染请启用 Playwright 驱动。
 */
@Component
public class HttpRenderDriver implements RenderDriver {
    public String name(){return "http";}
    public boolean available(){return true;}
    public RenderResult render(RenderOptions o) throws Exception {
        long deadline=System.currentTimeMillis()+Math.max(0,o.waitTimeoutMs);
        RenderResult last=null;
        while(true){
            last=fetch(o);
            if(StringUtils.isBlank(o.waitForSelector)) break;
            Document doc=Jsoup.parse(last.html,last.finalUrl==null?"":last.finalUrl);
            if(!doc.select(o.waitForSelector).isEmpty()) break;
            if(System.currentTimeMillis()>=deadline) break;
            if(o.context!=null) o.context.checkRunning();
            Thread.sleep(500);
        }
        if(o.settleMs>0) Thread.sleep(o.settleMs);
        return last;
    }
    private RenderResult fetch(RenderOptions o) throws Exception {
        if(o.url!=null && o.url.startsWith("file:")){
            String html=Files.readString(Path.of(java.net.URI.create(o.url)));
            return new RenderResult(html,o.url,200,name(),java.util.Map.of());
        }
        // 走可取消传输层：context 取消/超时时 disconnect 真停（原 jsoup execute 停不掉）
        org.gitlee.flow.core.io.HttpRequest request=org.gitlee.flow.core.io.HttpRequest.create()
            .url(o.url).timeout((int)Math.max(1000,o.waitTimeoutMs)).followRedirect(true);
        if(StringUtils.isNotBlank(o.userAgent)) request.header("User-Agent",o.userAgent);
        o.headers.forEach(request::header);
        org.gitlee.flow.core.io.HttpResponse r=request.execute(o.context);
        return new RenderResult(r.getHtml(),r.getFinalUrl()==null?o.url:r.getFinalUrl(),
            r.getStatusCode(),name(),r.getHeaders());
    }
    /** 选择器是否命中（纯函数，便于测试）。 */
    public static boolean selectorHit(String html,String selector){
        return StringUtils.isBlank(selector)||!Jsoup.parse(html==null?"":html).select(selector).isEmpty();
    }
}

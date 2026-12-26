package org.gitlee.flow.core.executor.shape;
import java.util.*;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.gitlee.flow.*;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.render.*;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.io.GitleeResponse;
import org.gitlee.flow.model.*;
import org.springframework.stereotype.Component;
/**
 * 浏览器渲染节点（shape=render）：JS 动态页面抓取，结果写入 resp（与请求节点一致）。
 * 属性：render-url / render-driver(auto|playwright|http) / render-wait-selector /
 * render-wait-timeout(ms) / render-settle(ms) / render-scroll-times / render-user-agent。
 * Playwright 未安装时回退 http 静态抓取并在日志告警，不假装执行了 JS。
 */
@Component
public class RenderExecutor implements ShapeExecutor, Grammerable {
    private final ExpressionEngine engine; private final RenderService renderService;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HttpNodeSupport support;
    public RenderExecutor(ExpressionEngine engine, RenderService renderService){
        this.engine=engine; this.renderService=renderService;
    }
    public String supportShape(){return "render";}
    public Shape shape(){
        Shape s=new Shape(); s.setName("render"); s.setTitle("浏览器渲染"); s.setLabel("浏览器渲染");
        s.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
        return s;
    }
    public void execute(GitleeNode node,GitleeContext context,Map<String,Object> variables){
        RenderOptions o=new RenderOptions(); o.context=context;
        Object url=engine.execute(node.getStringJsonValue("render-url"),variables);
        o.url=url==null?null:url.toString();
        if(StringUtils.isBlank(o.url)) throw new IllegalArgumentException("浏览器渲染节点未配置 render-url");
        o.driver=StringUtils.defaultIfBlank(node.getStringJsonValue("render-driver"),"auto");
        o.waitForSelector=node.getStringJsonValue("render-wait-selector");
        o.waitTimeoutMs=NumberUtils.toLong(node.getStringJsonValue("render-wait-timeout"),15000L);
        o.settleMs=NumberUtils.toLong(node.getStringJsonValue("render-settle"),0L);
        o.scrollTimes=NumberUtils.toInt(node.getStringJsonValue("render-scroll-times"),0);
        o.userAgent=node.getStringJsonValue("render-user-agent");
        String credentialRef=null;
        if(support!=null){ // 登录态凭据（与请求节点一致）
            credentialRef=node.getStringJsonValue("credential");
            if(StringUtils.isBlank(credentialRef)&&context.getRootNode()!=null)
                credentialRef=context.getRootNode().getStringJsonValue("credential");
            o.headers.putAll(support.credentialHeaders(node,context,variables));
        }
        try(AutoCloseable permit=support==null?()->{}:support.acquirePermit(o.url,node,context)){
            RenderResult r=renderService.render(o);
            if(support!=null) support.afterResponse(o.url,r.statusCode,r.headers,credentialRef,node,context,r.html,r.finalUrl);
            variables.put("resp",new RenderedResponse(r));
            variables.put("renderDriver",r.driver);
            context.debug("渲染 {} 完成，驱动={}，状态={}，html长度={}",o.url,r.driver,r.statusCode,r.html.length());
            if("http".equals(r.driver))
                context.info("提示：当前为 http 静态抓取（未执行 JS）；JS 动态页请安装 Playwright 并设 render-driver=playwright");
        }catch(java.util.concurrent.CancellationException e){
            throw e;
        }catch(Exception e){
            throw new RuntimeException("渲染失败 "+o.url+": "+e.getMessage(),e);
        }
    }
    public List<Grammer> grammers(){
        List<Grammer> g=Grammer.findGrammers(GitleeResponse.class,"resp","GitleeResponse",false);
        Grammer grammer=new Grammer(); grammer.setFunction("resp"); grammer.setComment("渲染结果");
        grammer.setOwner("GitleeResponse"); g.add(grammer); return g;
    }
}

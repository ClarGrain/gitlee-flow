package org.gitlee.flow.core.render;
import java.lang.reflect.*;
import java.util.*;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
/**
 * Playwright 真浏览器驱动（反射调用，不引入编译依赖）。
 * 启用方式：classpath 加入 com.microsoft.playwright:playwright 并安装浏览器，
 * 配置 gitlee.render.driver=playwright（或节点 render-driver=playwright）。
 * 未装依赖时 available()=false，RenderService 自动回退 http 并告警，不假装已渲染。
 */
@Component
public class PlaywrightRenderDriver implements RenderDriver {
    public String name(){return "playwright";}
    public boolean available(){
        try{Class.forName("com.microsoft.playwright.Playwright");return true;}
        catch(Throwable e){return false;}
    }
    public RenderResult render(RenderOptions o) throws Exception {
        if(!available()) throw new IllegalStateException("Playwright 未安装：请加入 playwright 依赖并执行 playwright install chromium");
        Class<?> pwCls=Class.forName("com.microsoft.playwright.Playwright");
        Object pw=pwCls.getMethod("create").invoke(null);
        // 取消/超时钩子：关闭 Playwright 驱动与浏览器进程，阻塞的 navigate/wait 立即报错真停
        java.util.concurrent.atomic.AtomicReference<Object> browserRef=new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        Runnable closeAll=() -> {
            if(!closed.compareAndSet(false,true)) return;
            Object browser=browserRef.get();
            if(browser!=null){ try{browser.getClass().getMethod("close").invoke(browser);}catch(Throwable ignore){} }
            try{pwCls.getMethod("close").invoke(pw);}catch(Throwable ignore){}
        };
        AutoCloseable hook=o.context==null?null:o.context.registerCancellationHook(closeAll);
        try{
            Object chromium=pwCls.getMethod("chromium").invoke(pw);
            Class<?> launchCls=Class.forName("com.microsoft.playwright.BrowserType$LaunchOptions");
            Object launch=launchCls.getDeclaredConstructor().newInstance();
            launchCls.getMethod("setHeadless",Boolean.class).invoke(launch,o.headless);
            if(StringUtils.isNotBlank(o.executablePath))
                launchCls.getMethod("setExecutablePath",java.nio.file.Path.class).invoke(launch,java.nio.file.Path.of(o.executablePath));
            Object browser=chromium.getClass().getMethod("launch",launchCls).invoke(chromium,launch);
            browserRef.set(browser);
            if(o.context!=null) o.context.checkRunning();
            try{
                Object page=browser.getClass().getMethod("newPage").invoke(browser);
                Class<?> pageCls=page.getClass();
                if(StringUtils.isNotBlank(o.userAgent)){
                    // UA 需在 context 层设置；此处尽力而为，失败不阻断
                    try{pageCls.getMethod("setExtraHTTPHeaders",Map.class).invoke(page,Map.of("User-Agent",o.userAgent));}catch(Exception ignore){}
                }
                if(!o.headers.isEmpty()) pageCls.getMethod("setExtraHTTPHeaders",Map.class).invoke(page,o.headers);
                Object resp=pageCls.getMethod("navigate",String.class).invoke(page,o.url);
                int status=200;
                if(resp!=null){try{status=(Integer)resp.getClass().getMethod("status").invoke(resp);}catch(Exception ignore){}}
                if(StringUtils.isNotBlank(o.waitForSelector)){
                    Class<?> waitCls=Class.forName("com.microsoft.playwright.Page$WaitForSelectorOptions");
                    Object wait=waitCls.getDeclaredConstructor().newInstance();
                    waitCls.getMethod("setTimeout",double.class).invoke(wait,(double)o.waitTimeoutMs);
                    pageCls.getMethod("waitForSelector",String.class,waitCls).invoke(page,o.waitForSelector,wait);
                }
                for(int i=0;i<o.scrollTimes;i++){
                    pageCls.getMethod("evaluate",String.class).invoke(page,"window.scrollTo(0, document.body.scrollHeight)");
                    Thread.sleep(600);
                }
                if(o.settleMs>0) Thread.sleep(o.settleMs);
                String html=(String)pageCls.getMethod("content").invoke(page);
                String finalUrl=(String)pageCls.getMethod("url").invoke(page);
                return new RenderResult(html,finalUrl,status,name(),Map.of());
            } finally { closeAll.run(); }
        } finally {
            closeAll.run();
            if(hook!=null){ try{hook.close();}catch(Exception ignore){} }
        }
    }
}

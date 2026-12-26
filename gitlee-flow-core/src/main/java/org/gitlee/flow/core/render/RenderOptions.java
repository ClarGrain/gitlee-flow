package org.gitlee.flow.core.render;
import java.util.*;
/** 浏览器渲染选项（节点属性与全局配置合并后的结果）。 */
public class RenderOptions {
    public String url; public String driver="auto"; public String waitForSelector;
    public long waitTimeoutMs=15000; public long settleMs=0; public String scrollSelector;
    public int scrollTimes=0; public String userAgent; public Map<String,String> headers=new LinkedHashMap<>();
    public String proxy; public boolean headless=true; public String executablePath;
    /** 执行上下文（取消钩子注册用，不参与配置合并） */
    public transient org.gitlee.flow.context.GitleeContext context;
}

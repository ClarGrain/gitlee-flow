package org.gitlee.flow.core.render;
/** 可插拔渲染驱动：http=静态抓取兜底，playwright=真浏览器（反射加载，classpath 有依赖才启用）。 */
public interface RenderDriver {
    String name();
    boolean available();
    RenderResult render(RenderOptions options) throws Exception;
}

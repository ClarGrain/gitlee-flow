package org.gitlee.flow.core.render;
import java.util.*;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
/** 渲染驱动选择：节点指定 > 全局配置 gitlee.render.driver；playwright 不可用时回退 http 并告警。 */
@Service
public class RenderService {
    private static final Logger log=LoggerFactory.getLogger(RenderService.class);
    private final List<RenderDriver> drivers;
    @Value("${gitlee.render.driver:auto}") private String configuredDriver;
    @Value("${gitlee.render.headless:true}") private boolean headless;
    @Value("${gitlee.render.executable-path:}") private String executablePath;
    public RenderService(List<RenderDriver> drivers){this.drivers=drivers;}
    public RenderResult render(RenderOptions o) throws Exception {
        o.headless=headless; if(StringUtils.isBlank(o.executablePath)) o.executablePath=executablePath;
        String want=StringUtils.defaultIfBlank(o.driver,"auto");
        if("auto".equalsIgnoreCase(want)) want=StringUtils.defaultIfBlank(configuredDriver,"auto");
        RenderDriver chosen=null;
        if("playwright".equalsIgnoreCase(want)||"auto".equalsIgnoreCase(want)){
            chosen=drivers.stream().filter(d->"playwright".equals(d.name())&&d.available()).findFirst().orElse(null);
            if(chosen==null && "playwright".equalsIgnoreCase(want))
                log.warn("render-driver=playwright 但 Playwright 未安装，回退 http 静态抓取（不执行 JS）");
        }
        if(chosen==null) chosen=drivers.stream().filter(d->"http".equals(d.name())).findFirst()
            .orElseThrow(()->new IllegalStateException("无可用渲染驱动"));
        log.info("渲染 {} 使用驱动 {}",o.url,chosen.name());
        return chosen.render(o);
    }
    public boolean playwrightAvailable(){
        return drivers.stream().anyMatch(d->"playwright".equals(d.name())&&d.available());
    }
}

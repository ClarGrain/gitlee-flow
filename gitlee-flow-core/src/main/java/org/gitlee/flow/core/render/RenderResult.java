package org.gitlee.flow.core.render;
import java.util.*;
public class RenderResult {
    public final String html; public final String finalUrl; public final int statusCode;
    public final String driver; public final Map<String,String> headers;
    public RenderResult(String html,String finalUrl,int statusCode,String driver,Map<String,String> headers){
        this.html=html==null?"":html; this.finalUrl=finalUrl; this.statusCode=statusCode;
        this.driver=driver; this.headers=headers==null?Map.of():headers;
    }
}

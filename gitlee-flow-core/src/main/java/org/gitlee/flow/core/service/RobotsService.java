package org.gitlee.flow.core.service;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.lang3.StringUtils;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
/**
 * robots.txt 检查（提示为主，不强制拦截）：抓取并缓存 10 分钟，按 User-agent 分组、
 * 最长匹配 Allow/Disallow 判定路径是否允许，并解析 Crawl-delay。
 */
@Service
public class RobotsService {
    private record Cache(String text,int status,long at){}
    private final Map<String,Cache> cache=new ConcurrentHashMap<>();
    public Map<String,Object> check(String url,String userAgent){
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("url",url);
        URI uri; try{uri=URI.create(url.trim());}catch(Exception e){throw new IllegalArgumentException("URL 不合法: "+url);}
        if(uri.getHost()==null) throw new IllegalArgumentException("URL 缺少域名: "+url);
        String origin=uri.getScheme()+"://"+uri.getAuthority();
        String robotsUrl=origin+"/robots.txt";
        out.put("robotsUrl",robotsUrl);
        Cache c=cache.get(origin);
        if(c==null||System.currentTimeMillis()-c.at()>600000){
            String text=""; int status=0;
            try{
                org.jsoup.Connection.Response r=Jsoup.connect(robotsUrl).timeout(5000)
                    .ignoreContentType(true).ignoreHttpErrors(true)
                    .userAgent("GitleeFlow-robots-check").execute();
                status=r.statusCode(); text=status>=200&&status<300?r.body():"";
            }catch(Exception e){ out.put("fetchError",String.valueOf(e.getMessage())); }
            c=new Cache(text,status,System.currentTimeMillis()); cache.put(origin,c);
        }
        out.put("robotsStatus",c.status());
        String path=StringUtils.defaultIfBlank(uri.getPath(),"/")+(uri.getRawQuery()==null?"":"?"+uri.getRawQuery());
        Map<String,Object> verdict=evaluate(c.text(),path,StringUtils.defaultIfBlank(userAgent,"*"));
        out.putAll(verdict);
        boolean allowed=Boolean.TRUE.equals(verdict.get("allowed"));
        out.put("hint",c.status()==404||c.text().isBlank()
            ? "未找到 robots.txt（或为空），默认允许抓取"
            : allowed ? "robots.txt 允许抓取该路径" : "robots.txt 禁止抓取该路径（"+verdict.get("matchedRule")+"），请确认授权后再运行");
        return out;
    }
    /** 纯函数判定：分组选择（指定 UA 组优先于 * 组）、最长规则匹配、* 与 $ 通配。 */
    public static Map<String,Object> evaluate(String robotsText,String path,String userAgent){
        Map<String,Object> out=new LinkedHashMap<>();
        List<String[]> rules=new ArrayList<>(); // [allow|disallow, pattern]
        Long crawlDelay=null;
        if(StringUtils.isNotBlank(robotsText)){
            // 先切分 UA 组
            List<Map<String,Object>> groups=new ArrayList<>();
            Map<String,Object> cur=null; boolean lastWasUa=false;
            for(String raw:robotsText.split("\\r?\\n")){
                String line=raw.replaceAll("#.*$","").trim();
                if(line.isEmpty()) continue;
                int i=line.indexOf(':'); if(i<0) continue;
                String key=line.substring(0,i).trim().toLowerCase(), val=line.substring(i+1).trim();
                if(key.equals("user-agent")){
                    if(cur==null||!lastWasUa){ cur=new LinkedHashMap<>(); cur.put("uas",new ArrayList<String>()); cur.put("rules",new ArrayList<String[]>()); groups.add(cur); }
                    @SuppressWarnings("unchecked") List<String> uas=(List<String>)cur.get("uas");
                    uas.add(val.toLowerCase()); lastWasUa=true;
                }else if(cur!=null){
                    lastWasUa=false;
                    if(key.equals("allow")||key.equals("disallow")){
                        @SuppressWarnings("unchecked") List<String[]> rs=(List<String[]>)cur.get("rules");
                        rs.add(new String[]{key,val});
                    }else if(key.equals("crawl-delay")){
                        try{cur.put("crawlDelay",Long.parseLong(val));}catch(Exception ignore){}
                    }
                }
            }
            String ua=userAgent==null?"*":userAgent.toLowerCase();
            Map<String,Object> chosen=null, star=null;
            for(Map<String,Object> g:groups){
                @SuppressWarnings("unchecked") List<String> uas=(List<String>)g.get("uas");
                if(uas.contains(ua)) chosen=g;
                if(uas.contains("*")) star=g;
            }
            Map<String,Object> g=chosen!=null?chosen:star;
            if(g!=null){
                @SuppressWarnings("unchecked") List<String[]> rs=(List<String[]>)g.get("rules");
                rules=rs; crawlDelay=(Long)g.get("crawlDelay");
            }
        }
        String bestRule=null; boolean bestAllow=true; int bestLen=-1;
        for(String[] r:rules){
            String pattern=r[1];
            if(pattern.isEmpty()) continue;
            if(matchesPattern(pattern,path)&&pattern.length()>bestLen){
                bestLen=pattern.length(); bestAllow=r[0].equals("allow"); bestRule=r[0]+": "+pattern;
            }
        }
        out.put("allowed",bestRule==null||bestAllow);
        out.put("matchedRule",bestRule);
        out.put("crawlDelaySeconds",crawlDelay);
        return out;
    }
    static boolean matchesPattern(String pattern,String path){
        StringBuilder re=new StringBuilder("^");
        for(char ch:pattern.toCharArray()){
            if(ch=='*') re.append(".*");
            else if(ch=='$') re.append("$");
            else re.append(java.util.regex.Pattern.quote(String.valueOf(ch)));
        }
        if(!pattern.endsWith("$")) re.append(".*");
        return path.matches(re.toString());
    }
}

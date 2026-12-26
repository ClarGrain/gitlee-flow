package org.gitlee.flow.core.executor.shape;
import java.lang.reflect.Array;
import java.util.*;
import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.*;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.service.DedupService;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.*;
import org.springframework.stereotype.Component;
/**
 * 增量去重节点（shape=dedup）：过滤已采数据，只把新数据放行到目标变量。
 * 属性：dedup-source 表达式（集合/单值）/ dedup-key-field（Map 字段名，空=元素本身）/
 * dedup-scope（隔离域，默认流程名）/ dedup-strategy skip|update（update=已采也放行但标记）/
 * dedup-target 目标变量（默认 dedup-result，同时写 dedupResult、dedupNewCount、dedupSkipCount）。
 * 标记延迟落库：执行中只查库+context 内暂存本地判重，输出成功落库后统一 flush，
 * 进程被杀不丢数据（见 GitleeContext.PendingDedupMark）。
 */
@Component
public class DedupExecutor implements ShapeExecutor, Grammerable {
    private final ExpressionEngine engine; private final DedupService dedupService;
    public DedupExecutor(ExpressionEngine engine,DedupService dedupService){
        this.engine=engine; this.dedupService=dedupService;
    }
    public String supportShape(){return "dedup";}
    public Shape shape(){
        Shape s=new Shape(); s.setName("dedup"); s.setTitle("增量去重"); s.setLabel("增量去重");
        s.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAACbUlEQVRYR+2XTXLTQBCFX5sF7DALsHaYE+AbxD4ByQlITmDrBCQnGHMClBMkOUHMCRAnIOwU2JhdssCPamnkkmRJM5KTKqpgqryxpqe/7unpH0HHFRhOIXhPYCLARMUJxALEIM6TUFZdjhTfzS8NJ08EBsDUIbP6TYQ/Q4l9zvYCUKspuBBg6HMogbUQRz7ecAKo5QPBta/yHFAhNsTM5QknQLDkNwBjH8tr9twkC3nTJtsKEBgeQ/Cpp/JMjDhJQomazmgFGBleiuDdPgAkrm5DOewFECzJfZTnsslCGg1NPwSGYwqMCOJkLme54GMAvDI8HAjmG+Ljj1AuUwD754VVHCULORkaDp/ZRLOvF+6AeB3KuhRTWdI63rqmct8RBmgMnD5AJCZCLNO4JL7eA1OF2gKoxU+BlQje9lHgK1NUrjKl4OgMQcxsLVj6gFeV7wDYgDyF4IOPRXl0B4YrCA6cMsRZEsppcd/O8wgM/wP8Yx4YGWqiLOZ7rXxe1a9zEAI3yH5ZnSKuZJ902wNg56FImobLKVd7PveTAtAZgPgMYNszbrJesrz+hmeoHrh2JpUeHtgQR1oBXYno0QBAzKqNam2jMDJci+C5ywtdY+COeKEVsNUD+nFkqMVl/pAATa1ZrQfsEPLlIQHq7r+2GqYlOZsD0rGrbXW5Ah3f7olZ6xVUlWv9bqvzXgDEdwhe275hB6LcERUtt/18YBjpMFrnCSeA7fuKvWDVE1uAkqLKMJEeAGiVTC3JVxMAiV8CLIoDSV1DWooBLUqqpCpYVGjTtg4ZY03XJYBsTF8TiKrJJj8jhyAR3oaSNqh/AKendd/nwfiIAAAAAElFTkSuQmCC");
        return s;
    }
    public void execute(GitleeNode node,GitleeContext context,Map<String,Object> variables){
        String sourceExpr=node.getStringJsonValue("dedup-source");
        if(StringUtils.isBlank(sourceExpr)) throw new IllegalArgumentException("增量去重节点未配置 dedup-source");
        Object source=engine.execute(sourceExpr,variables);
        String keyField=node.getStringJsonValue("dedup-key-field");
        String scope=StringUtils.defaultIfBlank(node.getStringJsonValue("dedup-scope"),
            context.getRootNode()==null?"default":StringUtils.defaultIfBlank(context.getRootNode().getStringJsonValue("flowName"),"default"));
        boolean update="update".equalsIgnoreCase(node.getStringJsonValue("dedup-strategy"));
        List<Object> items=toList(source);
        List<Object> kept=new ArrayList<>(); int skipped=0;
        for(Object item:items){
            String key=keyOf(item,keyField);
            boolean isNew;
            if(context.isDebugMode()){
                // 调试隔离：不写去重库，仅本 context 本地判重（identity 用规范化 hash，
                // 与正式判重一致，等价 URL 写法只放行一次）
                isNew=context.markDebugDedupIfNew(scope,DedupService.hash(scope,key));
            }else{
                // 不立即写去重库：先查库判跨执行重复，再暂存标记到 context 做批内
                // 本地判重；标记在执行收尾、输出成功落库后统一 flush。进程被杀时
                // 标记未落库、输出也未落库，重启重跑不会被误跳过丢数据。
                // update 策略同样暂存：已采 key 放行，flush 时 markIfNew 刷新 hit_count；
                // 本执行内重复 key 每次都放行（与原语义一致），occurrences 累计命中。
                boolean seenInDb=dedupService.seen(scope,key);
                boolean localFirst=context.addPendingDedupMark(scope,key,DedupService.hash(scope,key));
                isNew=localFirst&&!seenInDb;
            }
            if(isNew||update) kept.add(item); else skipped++;
        }
        String target=StringUtils.defaultIfBlank(node.getStringJsonValue("dedup-target"),"dedup-result").trim();
        variables.put(target,kept); variables.put("dedupResult",kept);
        variables.put("dedupNewCount",kept.size()); variables.put("dedupSkipCount",skipped);
        context.debug("增量去重 scope={} 输入={} 放行={} 跳过={} 策略={}",scope,items.size(),kept.size(),skipped,update?"update":"skip");
    }
    public static List<Object> toList(Object source){
        if(source==null) return List.of();
        if(source instanceof Collection<?> c) return new ArrayList<>(c);
        if(source.getClass().isArray()){
            List<Object> l=new ArrayList<>(); for(int i=0;i<Array.getLength(source);i++) l.add(Array.get(source,i)); return l;
        }
        return List.of(source);
    }
    public static String keyOf(Object item,String keyField){
        if(item==null) return "";
        if(StringUtils.isNotBlank(keyField)&&item instanceof Map<?,?> m){
            Object v=m.get(keyField.trim()); return v==null?"":v.toString();
        }
        return item.toString();
    }
    public List<Grammer> grammers(){
        Grammer g=new Grammer(); g.setFunction("dedupResult"); g.setComment("去重后新数据");
        g.setReturns(List.of("List")); return List.of(g);
    }
}

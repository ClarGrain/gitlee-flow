package org.gitlee.flow.core.executor.shape;
import java.util.*;
import org.gitlee.flow.core.render.HttpRenderDriver;
import org.gitlee.flow.core.service.DedupService;
/** 离线无 JUnit jar 时以 main+断言运行：java -cp ... RenderDedupUpsertTest */
public class RenderDedupUpsertTest {
    static void eq(Object a,Object b,String msg){ if(!Objects.equals(a,b)) throw new AssertionError(msg+" expect="+b+" actual="+a); }
    public static void main(String[] args){
        eq(ExecuteSQLExecutor.buildUpsertSql("insert into t(id,name,price) values(?,?,?)","id"),
           "insert into t(id,name,price) values(?,?,?) ON DUPLICATE KEY UPDATE name=VALUES(name),price=VALUES(price)","upsert basic");
        eq(ExecuteSQLExecutor.buildUpsertSql("insert into t(id,name) values(?,?) ON DUPLICATE KEY UPDATE name=VALUES(name)","id"),
           "insert into t(id,name) values(?,?) ON DUPLICATE KEY UPDATE name=VALUES(name)","upsert idempotent");
        eq(ExecuteSQLExecutor.buildUpsertSql("insert into t(id) values(?)","id"),"insert into t(id) values(?)","upsert all key");
        eq(DedupExecutor.keyOf(Map.of("url","https://a"),"url"),"https://a","dedup key field");
        eq(DedupExecutor.keyOf("x",null),"x","dedup key self");
        eq(DedupService.hash("s","k").length(),64,"hash len");
        if(DedupService.hash("s1","k").equals(DedupService.hash("s2","k"))) throw new AssertionError("scope isolation");
        eq(HttpRenderDriver.selectorHit("<div class='item'>1</div>",".item"),true,"selector hit");
        eq(HttpRenderDriver.selectorHit("<div>1</div>",".item"),false,"selector miss");
        System.out.println("ALL PASS");
    }
}

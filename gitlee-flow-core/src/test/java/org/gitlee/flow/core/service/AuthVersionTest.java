package org.gitlee.flow.core.service;
import java.util.*;
/** 离线无 JUnit jar 时以 main+断言运行：java -cp ... AuthVersionTest */
public class AuthVersionTest {
    static void eq(Object a,Object b,String msg){ if(!Objects.equals(a,b)) throw new AssertionError(msg+" expect="+b+" actual="+a); }
    public static void main(String[] args){
        String h=UserService.hashPassword("admin123");
        if(!h.startsWith("pbkdf2$")) throw new AssertionError("hash format");
        eq(UserService.verifyPassword("admin123",h),true,"verify ok");
        eq(UserService.verifyPassword("wrong",h),false,"verify wrong");
        eq(UserService.verifyPassword("admin123","garbage"),false,"verify garbage");
        if(UserService.hashPassword("admin123").equals(h)) throw new AssertionError("salt random");
        String a="<mxGraphModel><root><mxCell vertex=\"1\"><JsonProperty>{&quot;shape&quot;:&quot;start&quot;}</JsonProperty></mxCell>"
            +"<mxCell edge=\"1\"/></root></mxGraphModel>";
        String b=a.replace("</root>","<mxCell vertex=\"1\"><JsonProperty>{&quot;shape&quot;:&quot;request&quot;}</JsonProperty></mxCell></root>");
        Map<String,Object> d=FlowVersionService.diffSummary(a,b);
        eq(d.get("nodesFrom"),1,"nodes from"); eq(d.get("nodesTo"),2,"nodes to");
        eq(d.get("edgesFrom"),1,"edges from");
        eq(((Map<?,?>)d.get("shapesTo")).get("request"),1,"shape request");
        System.out.println("ALL PASS");
    }
}

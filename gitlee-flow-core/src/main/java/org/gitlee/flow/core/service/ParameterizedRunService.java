package org.gitlee.flow.core.service;
import java.util.*;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.model.ExecutionRecord;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.model.GitleeOutput;
import org.springframework.stereotype.Service;
/**
 * 参数化运行 + 小样本试跑：params 覆盖/注入流程变量，limit 限量
 * （循环次数截断 + 输出条数截断，见 Gitlee/GitleeContext 的 __limit 处理）。
 * trial=true 时默认 limit=10 且 triggerType=TEST；async=true 后台运行立即返回。
 */
@Service
public class ParameterizedRunService {
    private final Gitlee gitlee; private final GitleeFlowService flowService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    public ParameterizedRunService(Gitlee gitlee,GitleeFlowService flowService,
            org.springframework.jdbc.core.JdbcTemplate jdbc){
        this.gitlee=gitlee; this.flowService=flowService; this.jdbc=jdbc;
    }
    /** 流程参数 schema（root param-schema） */
    public java.util.List<java.util.Map<String,Object>> paramSchema(String id){
        GitleeFlow flow=flowService.get(id);
        return FlowTransferService.parseParamSchema(flow==null?null:flow.getXml());
    }
    public Map<String,Object> run(String id,Map<String,Object> params,Integer limit,boolean trial,boolean async){
        GitleeFlow flow=flowService.get(id);
        if(flow==null||flow.getXml()==null) throw new IllegalArgumentException("流程不存在: "+id);
        int effectiveLimit=limit==null?(trial?10:0):Math.max(0,limit);
        // 参数 schema 校验/补默认/类型转换
        Map<String,Object> effectiveParams=FlowTransferService.applyParamSchema(
            FlowTransferService.parseParamSchema(flow.getXml()),params);
        Map<String,Object> variables=new HashMap<>();
        variables.putAll(effectiveParams);
        String historyId=saveHistory(flow,effectiveParams,effectiveLimit,trial);
        if(effectiveLimit>0) variables.put("__limit",effectiveLimit);
        variables.put("__trial",trial);
        String trigger=trial?ExecutionRecord.TRIGGER_TEST:ExecutionRecord.TRIGGER_MANUAL;
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("flowId",id); out.put("flowName",flow.getName());
        out.put("limit",effectiveLimit); out.put("trial",trial);
        out.put("paramKeys",new ArrayList<>(effectiveParams.keySet())); out.put("historyId",historyId); out.put("params",effectiveParams);
        if(async){
            new Thread(()->{
                try{ gitlee.run(flow,variables,trigger); }catch(Exception ignore){/* 已落执行历史 */}
            },"gf-param-run-"+id).start();
            out.put("async",true); out.put("message","已在后台运行，可在运行记录查看结果");
            return out;
        }
        long start=System.currentTimeMillis();
        List<GitleeOutput> outputs=gitlee.run(flow,variables,trigger);
        out.put("async",false);
        out.put("outputCount",outputs.size());
        out.put("durationMs",System.currentTimeMillis()-start);
        List<Map<String,Object>> preview=new ArrayList<>();
        for(GitleeOutput o:outputs.subList(0,Math.min(outputs.size(),50))){
            Map<String,Object> m=new LinkedHashMap<>();
            m.put("nodeName",o.getNodeName());
            Map<String,Object> values=new LinkedHashMap<>();
            for(int i=0;i<o.getOutputNames().size();i++)
                values.put(o.getOutputNames().get(i),stringify(o.getValues().get(i)));
            m.put("values",values); preview.add(m);
        }
        out.put("outputs",preview);
        if(trial) out.put("trialId",saveTrial(flow,effectiveParams,preview,outputs.size()));
        return out;
    }
    static Object stringify(Object v){
        if(v==null||v instanceof Number||v instanceof Boolean) return v;
        String s=String.valueOf(v);
        return s.length()>1000?s.substring(0,1000)+"…":s;
    }

    String saveHistory(GitleeFlow flow,Map<String,Object> params,int limit,boolean trial){
        String id=UUID.randomUUID().toString().replace("-","");
        try{ jdbc.update("insert into sp_run_history (id,flow_id,flow_name,params_json,run_limit,trial,create_date) values (?,?,?,?,?,?,?)",
            id,flow.getId(),flow.getName(),com.alibaba.fastjson2.JSON.toJSONString(params),limit,trial?"1":"0",new Date());
        }catch(Exception ignore){ return null; }
        return id;
    }
    /** 历史原参数列表（最近 20 条） */
    public List<Map<String,Object>> history(String flowId){
        try{
            return jdbc.queryForList(
              "select id,flow_id as flowId,flow_name as flowName,params_json as paramsJson,run_limit as runLimit,trial,create_date as createDate from sp_run_history where flow_id=? order by create_date desc limit 20",
              flowId);
        }catch(Exception e){ return List.of(); }
    }
    /** 按历史原参数重跑 */
    public Map<String,Object> rerun(String historyId,boolean async){
        Map<String,Object> h;
        try{ h=jdbc.queryForMap("select flow_id,params_json,run_limit,trial from sp_run_history where id=?",historyId); }
        catch(Exception e){ throw new IllegalArgumentException("运行历史不存在: "+historyId); }
        @SuppressWarnings("unchecked")
        Map<String,Object> params=com.alibaba.fastjson2.JSON.parseObject(String.valueOf(h.get("params_json")),Map.class);
        Integer limit=h.get("run_limit")==null?null:((Number)h.get("run_limit")).intValue();
        boolean trial="1".equals(String.valueOf(h.get("trial")));
        return run(String.valueOf(h.get("flow_id")),params,limit,trial,async);
    }
    String saveTrial(GitleeFlow flow,Map<String,Object> params,List<Map<String,Object>> preview,int count){
        String id=UUID.randomUUID().toString().replace("-","");
        try{ jdbc.update("insert into sp_trial_result (id,flow_id,flow_name,params_json,outputs_json,output_count,status,create_date) values (?,?,?,?,?,?,?,?)",
            id,flow.getId(),flow.getName(),com.alibaba.fastjson2.JSON.toJSONString(params),
            com.alibaba.fastjson2.JSON.toJSONString(preview),count,"TEMP",new Date());
        }catch(Exception ignore){ return null; }
        return id;
    }
    public List<Map<String,Object>> trials(String flowId){
        try{
            return jdbc.queryForList(
              "select id,flow_id as flowId,flow_name as flowName,params_json as paramsJson,output_count as outputCount,status,create_date as createDate,promote_date as promoteDate from sp_trial_result where flow_id=? order by create_date desc limit 20",
              flowId);
        }catch(Exception e){ return List.of(); }
    }
    /** 试跑临时集转正式（status TEMP->FORMAL） */
    public Map<String,Object> promoteTrial(String trialId){
        int n;
        try{ n=jdbc.update("update sp_trial_result set status='FORMAL',promote_date=? where id=? and status='TEMP'",new Date(),trialId); }
        catch(Exception e){ throw new IllegalArgumentException("试跑集不存在: "+trialId); }
        if(n==0) throw new IllegalArgumentException("试跑集不存在或已转正式: "+trialId);
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("trialId",trialId); out.put("status","FORMAL");
        out.put("message","试跑临时集已转正式数据集");
        return out;
    }
}

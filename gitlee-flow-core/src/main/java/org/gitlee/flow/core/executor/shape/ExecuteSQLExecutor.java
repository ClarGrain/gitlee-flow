package org.gitlee.flow.core.executor.shape;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.Grammerable;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.utils.DataSourceUtils;
import org.gitlee.flow.core.utils.ExtractUtils;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.Grammer;
import org.gitlee.flow.model.GitleeNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * SQL执行器
 * @author jmxd
 *
 */
@Component
public class ExecuteSQLExecutor implements ShapeExecutor,Grammerable{
	
	public static final String DATASOURCE_ID = "datasourceId";
	
	public static final String SQL = "sql";
	
	public static final String STATEMENT_TYPE = "statementType";
	
	public static final String STATEMENT_SELECT = "select";
	
	public static final String STATEMENT_INSERT = "insert";
	
	public static final String STATEMENT_UPDATE = "update";
	
	public static final String STATEMENT_DELETE = "delete";
	
	/** upsert：INSERT ... ON DUPLICATE KEY UPDATE，主键列由 upsert-key-columns 指定（逗号分隔），其余列自动更新 */
	public static final String STATEMENT_UPSERT = "upsert";
	
	public static final String UPSERT_KEY_COLUMNS = "upsert-key-columns";
	
	@Autowired
	private ExpressionEngine engine;

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String,Object> variables) {
		String dsId = node.getStringJsonValue(DATASOURCE_ID);
		String sql = node.getStringJsonValue(SQL);
		if(!StringUtils.isNotBlank(dsId)){
			context.debug("数据源ID为空！");
		}else if(!StringUtils.isNotBlank(sql)){
			context.debug("sql为空！");
		}else{
			JdbcTemplate template = new JdbcTemplate(DataSourceUtils.getDataSource(dsId));
			//把变量替换成占位符
			List<String> parameters = ExtractUtils.getMatchers(sql, "#(.*?)#", true);
			sql = sql.replaceAll("#(.*?)#", "?");
			int size = parameters.size();
			Object[] params = new Object[size];
			for (int i = 0;i<size;i++) {
				params[i] = engine.execute(parameters.get(i), variables);
			}
			String statementType = node.getStringJsonValue(STATEMENT_TYPE);
			context.debug("执行sql：{}",sql);
			if(STATEMENT_SELECT.equals(statementType)){
				List<Map<String, Object>> rs = null;
				try{
					rs = template.queryForList(sql, params);
					rs = rs == null ? new ArrayList<>() : rs;
					variables.put("rs", rs);
				}catch(Exception e){
					context.error("执行sql出错,异常信息:{}",e);
					ExceptionUtils.wrapAndThrow(e);
				}
			}else if(STATEMENT_UPSERT.equals(statementType)){
				try{
					String upsertSql = buildUpsertSql(sql, node.getStringJsonValue(UPSERT_KEY_COLUMNS));
					context.debug("执行upsert：{}",upsertSql);
					variables.put("rs", template.update(upsertSql, params));
				}catch(Exception e){
					context.error("执行upsert出错,异常信息:{}",e);
					variables.put("rs", -1);
					ExceptionUtils.wrapAndThrow(e);
				}
			}else if(STATEMENT_UPDATE.equals(statementType) || STATEMENT_INSERT.equals(statementType) || STATEMENT_DELETE.equals(statementType)){
				try{
					variables.put("rs", template.update(sql, params));
				}catch(Exception e){
					context.error("执行sql出错,异常信息:{}",e);
					variables.put("rs", -1);
					ExceptionUtils.wrapAndThrow(e);
				}
			}
		}
	}

	/** INSERT INTO t(a,b,c) VALUES(?,?,?) + 主键 a -> ON DUPLICATE KEY UPDATE b=VALUES(b),c=VALUES(c)；已带该子句原样返回。 */
	public static String buildUpsertSql(String insertSql, String keyColumns){
		if(insertSql == null) throw new IllegalArgumentException("upsert SQL为空");
		String sql = insertSql.trim();
		if(sql.endsWith(";")) sql = sql.substring(0, sql.length()-1).trim();
		if(sql.toLowerCase().contains("on duplicate key")) return sql;
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)insert\\s+into\\s+[^\\(]+\\(([^)]+)\\)").matcher(sql);
		if(!m.find()) throw new IllegalArgumentException("upsert需写明列清单，如 insert into t(id,name) values(#id#,#name#)");
		java.util.Set<String> keys = new java.util.HashSet<>();
		if(keyColumns != null) for(String k : keyColumns.split(",")) if(!k.trim().isEmpty()) keys.add(k.trim().replace("`","").toLowerCase());
		java.util.List<String> updates = new java.util.ArrayList<>();
		for(String col : m.group(1).split(",")){
			String c = col.trim();
			if(c.isEmpty() || keys.contains(c.replace("`","").toLowerCase())) continue;
			updates.add(c + "=VALUES(" + c + ")");
		}
		if(updates.isEmpty()) return sql;
		return sql + " ON DUPLICATE KEY UPDATE " + String.join(",", updates);
	}
	
	@Override
	public String supportShape() {
		return "executeSql";
	}

	@Override
	public List<Grammer> grammers() {
		Grammer grammer = new Grammer();
		grammer.setComment("执行SQL结果");
		grammer.setFunction("rs");
		grammer.setReturns(Arrays.asList("List<Map<String,Object>>","int"));
		return Arrays.asList(grammer);
	}

	
}

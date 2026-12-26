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
			return;
		}
		if(!StringUtils.isNotBlank(sql)){
			context.debug("sql为空！");
			return;
		}
		String statementType = node.getStringJsonValue(STATEMENT_TYPE);
		boolean select = STATEMENT_SELECT.equals(statementType);
		if (context.isDebugMode() && (!select || !isReadOnlySql(sql))) {
			// 调试隔离：写 SQL（insert/update/delete/upsert，或伪装成 select 的写语句）
			// 只模拟不落库；真只读 SELECT 才允许调试执行。
			variables.put("rs", select ? new ArrayList<>() : 0);
			context.info("调试隔离：SQL 未真实执行（模拟）statementType={}", statementType);
			return;
		}
		JdbcTemplate template = new JdbcTemplate(DataSourceUtils.getDataSource(dsId));
		//把变量替换成占位符
		List<String> parameters = ExtractUtils.getMatchers(sql, "#(.*?)#", true);
		sql = sql.replaceAll("#(.*?)#", "?");
		Object[] params = new Object[parameters.size()];
		for (int i = 0;i<parameters.size();i++) {
			params[i] = engine.execute(parameters.get(i), variables);
		}
		context.debug("执行sql：{}",sql);
		try{
			if(select){
				variables.put("rs", queryCancellable(template, sql, params, context));
			}else if(STATEMENT_UPSERT.equals(statementType)){
				String upsertSql = buildUpsertSql(sql, node.getStringJsonValue(UPSERT_KEY_COLUMNS));
				context.debug("执行upsert：{}",upsertSql);
				variables.put("rs", updateCancellable(template, upsertSql, params, context));
			}else if(STATEMENT_UPDATE.equals(statementType) || STATEMENT_INSERT.equals(statementType) || STATEMENT_DELETE.equals(statementType)){
				variables.put("rs", updateCancellable(template, sql, params, context));
			}
		}catch(java.util.concurrent.CancellationException e){
			throw e;
		}catch(Exception e){
			context.error("执行sql出错,异常信息:{}",e);
			if(!select) variables.put("rs", -1);
			if(!context.isRunning()){
				throw new java.util.concurrent.CancellationException("SQL 已取消/超时停止");
			}
			ExceptionUtils.wrapAndThrow(e);
		}
	}

	/**
	 * 只读 SQL 判定（调试放行 SELECT 用）：单条语句、以 select/with 开头，
	 * 且不含写/DDL/锁/文件导出等关键字。宁可误拦（模拟）不可误放写库。
	 */
	public static boolean isReadOnlySql(String sql){
		if(sql == null) return false;
		String normalized = sql.trim().toLowerCase(java.util.Locale.ROOT);
		if(normalized.endsWith(";")) normalized = normalized.substring(0, normalized.length()-1).trim();
		if(normalized.contains(";")) return false;
		if(!(normalized.startsWith("select ") || normalized.startsWith("select\n")
				|| normalized.startsWith("select\t") || normalized.startsWith("with "))) return false;
		return !java.util.regex.Pattern.compile(
			"\\b(insert|update|delete|replace|merge|drop|alter|truncate|create|grant|revoke|call|lock|unlock|into\\s+outfile|into\\s+dumpfile|load_file|for\\s+update)\\b")
			.matcher(normalized).find();
	}

	/** 可取消查询：注册 Statement.cancel 钩子 + queryTimeout，取消/超时真停数据库端执行 */
	private List<Map<String, Object>> queryCancellable(JdbcTemplate template, String sql,
			Object[] params, GitleeContext context) {
		return template.execute((java.sql.Connection connection) -> {
			try (java.sql.PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
				bind(statement, params);
				try (GitleeContext.CancellationHook hook = registerStatementCancel(statement, context);
						java.sql.ResultSet rs = statement.executeQuery()) {
					List<Map<String, Object>> rows = new ArrayList<>();
					java.sql.ResultSetMetaData meta = rs.getMetaData();
					while (rs.next()) {
						context.checkRunning();
						Map<String, Object> row = new java.util.LinkedHashMap<>();
						for (int i = 1; i <= meta.getColumnCount(); i++) {
							row.put(meta.getColumnLabel(i), rs.getObject(i));
						}
						rows.add(row);
					}
					return rows;
				}
			}
		});
	}

	private int updateCancellable(JdbcTemplate template, String sql, Object[] params, GitleeContext context) {
		Integer updated = template.execute((java.sql.Connection connection) -> {
			try (java.sql.PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
				bind(statement, params);
				try (GitleeContext.CancellationHook hook = registerStatementCancel(statement, context)) {
					return statement.executeUpdate();
				}
			}
		});
		return updated == null ? 0 : updated;
	}

	private static GitleeContext.CancellationHook registerStatementCancel(java.sql.Statement statement, GitleeContext context) {
		return context.registerCancellationHook(() -> {
			try { statement.cancel(); } catch (Exception ignored) { }
		});
	}

	private static void bind(java.sql.PreparedStatement statement, Object[] params) throws java.sql.SQLException {
		for (int i = 0; i < params.length; i++) {
			statement.setObject(i + 1, params[i]);
		}
	}

	/** 单条 SQL 执行上限（秒）：超时由驱动取消语句，不无限占用连接 */
	static final int QUERY_TIMEOUT_SECONDS = 120;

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

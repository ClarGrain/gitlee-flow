package org.gitlee.flow.core.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 新增表（执行历史 / 代理池）的幂等建表：MySQL 8 与 H2 MySQL 兼容模式均可执行，
 * 因此 ddl-auto=none 时新表也能自动建好；存量库无需手工跑 SQL（db/gitleeflow.sql 同步了建表语句）。
 * 建表/建索引失败只告警不阻断启动（如权限不足时由运维按 SQL 脚本建表）。
 */
@Component
@Order(0)
public class SchemaInitializer implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(SchemaInitializer.class);

	private final JdbcTemplate jdbcTemplate;

	public SchemaInitializer(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	@Override
	public void run(ApplicationArguments args) {
		exec("create table if not exists sp_execution_record ("
				+ "id varchar(32) not null, flow_id varchar(64), flow_name varchar(128), "
				+ "trigger_type varchar(16), status varchar(32), start_time datetime, end_time datetime, "
				+ "duration_ms bigint, output_count int, error_message text, quality_json longtext, "
				+ "create_date datetime, "
				+ "primary key (id))");
		exec("create table if not exists sp_proxy ("
				+ "id varchar(32) not null, host varchar(255), port int, protocol varchar(16), "
				+ "username varchar(128), password varchar(255), enabled char(1) default '1', "
				+ "remark varchar(255), create_date datetime, primary key (id))");
		// 索引：MySQL 不支持 create index if not exists，重复创建会报错，忽略即可；H2 支持该语法
		execQuiet("create index idx_exec_flow_time on sp_execution_record (flow_id, start_time)");
		execQuiet("create index idx_exec_status_time on sp_execution_record (status, start_time)");
		exec("create table if not exists sp_dedup_record ("
				+ "id varchar(32) not null, scope varchar(128), key_hash varchar(64) not null, "
				+ "key_value varchar(512), flow_id varchar(64), hit_count int default 1, "
				+ "create_date datetime, update_date datetime, primary key (id))");
		execQuiet("create unique index uk_dedup_key_hash on sp_dedup_record (key_hash)");
		execQuiet("create index idx_dedup_scope on sp_dedup_record (scope)");
		exec("create table if not exists sp_flow_version ("
				+ "id varchar(32) not null, flow_id varchar(64), version_no int, name varchar(128), "
				+ "xml longtext, cron varchar(255), remark varchar(512), created_by varchar(64), "
				+ "create_date datetime, primary key (id))");
		execQuiet("create unique index uk_flow_version on sp_flow_version (flow_id, version_no)");
		exec("create table if not exists sp_user ("
				+ "id varchar(32) not null, username varchar(64) not null, password_hash varchar(255), "
				+ "role varchar(16) default 'viewer', enabled char(1) default '1', "
				+ "create_date datetime, last_login datetime, primary key (id))");
		execQuiet("create unique index uk_user_username on sp_user (username)");
		exec("create table if not exists sp_audit_log ("
				+ "id varchar(32) not null, username varchar(64), action varchar(128), target varchar(255), "
				+ "detail varchar(512), ip varchar(64), create_date datetime, primary key (id))");
		execQuiet("create index idx_audit_time on sp_audit_log (create_date)");
		execQuiet("create index idx_proxy_enabled on sp_proxy (enabled)");
		// 存量库补列：quality_json 已存在时 alter 报错，容错忽略（MySQL/H2 均可）
		execQuiet("alter table sp_execution_record add column quality_json longtext");
		// 存量库补宽：status 旧 varchar(16) 装不下 PARTIALLY_SUCCEEDED(19)，finish 提交会抛错
		// 并阻断其后的输出/checkpoint 落库。MySQL 用 modify column、H2 用 alter column，
		// 两条都试（不支持的那条容错忽略），加宽幂等可重复执行。
		execQuiet("alter table sp_execution_record modify column status varchar(32)");
		execQuiet("alter table sp_execution_record alter column status varchar(32)");
		// 告警中心：规则 + 记录
		exec("create table if not exists sp_alert_rule ("
				+ "id varchar(32) not null, name varchar(128), flow_id varchar(64), "
				+ "type varchar(32), threshold double, window_minutes int, min_samples int, "
				+ "webhook_url varchar(512), enabled char(1) default '1', cooldown_minutes int, "
				+ "create_date datetime, primary key (id))");
		execQuiet("create index idx_alert_rule_enabled on sp_alert_rule (enabled)");
		exec("create table if not exists sp_alert_record ("
				+ "id varchar(32) not null, rule_id varchar(32), rule_name varchar(128), "
				+ "flow_id varchar(64), flow_name varchar(128), level varchar(16), "
				+ "message varchar(1024), status varchar(16), notified char(1) default '0', "
				+ "create_date datetime, primary key (id))");
		execQuiet("create index idx_alert_record_status_time on sp_alert_record (status, create_date)");
		execQuiet("create index idx_alert_record_rule_flow_time on sp_alert_record (rule_id, flow_id, create_date)");
		// 第一批：checkpoint / 执行输出 / API Key / 异步导出任务
		exec("create table if not exists sp_execution_checkpoint ("
				+ "id varchar(32) not null, execution_id varchar(32), flow_id varchar(64), flow_name varchar(128), "
				+ "flow_xml longtext, status varchar(16), failed_node_id varchar(64), failed_node_name varchar(128), "
				+ "variables_json longtext, completed_nodes_json longtext, loop_progress_json longtext, "
				+ "cursor_json longtext, success_count int, failure_count int, failed_queue_json longtext, "
				+ "lease_owner varchar(64), lease_until datetime, lease_version bigint default 0, "
				+ "error_message text, failure_category varchar(32), status_code int, snapshot_html longtext, "
				+ "resumed_execution_id varchar(32), create_date datetime, update_date datetime, primary key (id))");
		execQuiet("create index idx_checkpoint_execution on sp_execution_checkpoint (execution_id, status)");
		// 存量库补列：租约 fencing token（已存在时 alter 报错容错忽略）
		execQuiet("alter table sp_execution_checkpoint add column lease_version bigint default 0");
		exec("create table if not exists sp_execution_output ("
				+ "id varchar(32) not null, execution_id varchar(32), flow_id varchar(64), "
				+ "node_id varchar(64), node_name varchar(128), row_index int, data_json longtext, "
				+ "idempotency_key varchar(96), create_date datetime, primary key (id))");
		execQuiet("create unique index uk_output_idempotency on sp_execution_output (idempotency_key)");
		execQuiet("create index idx_output_execution on sp_execution_output (execution_id, row_index)");
		execQuiet("create index idx_output_flow_time on sp_execution_output (flow_id, create_date)");
		exec("create table if not exists sp_api_key ("
				+ "id varchar(32) not null, name varchar(128), key_hash varchar(64), enabled char(1) default '1', "
				+ "rate_limit_per_min int default 60, create_date datetime, last_used_date datetime, primary key (id))");
		execQuiet("create unique index uk_api_key_hash on sp_api_key (key_hash)");
		exec("create table if not exists sp_export_task ("
				+ "id varchar(32) not null, execution_id varchar(32), flow_id varchar(64), format varchar(16), "
				+ "status varchar(16), content longtext, row_count int, error_message varchar(512), "
				+ "expires_at datetime, create_date datetime, update_date datetime, primary key (id))");
		// 存量库补列（已存在时 alter 报错容错忽略）
		execQuiet("alter table sp_execution_record add column failure_category varchar(32)");
		execQuiet("alter table sp_execution_record add column snapshot_html longtext");
		execQuiet("alter table sp_execution_record add column node_timings_json longtext");
	}

	private void exec(String sql) {
		try {
			jdbcTemplate.execute(sql);
		} catch (Exception e) {
			log.warn("自动建表失败（可按 db/gitleeflow.sql 手工建表）: {} -> {}", sql, e.getMessage());
		}
	}

	private void execQuiet(String sql) {
		try {
			jdbcTemplate.execute(sql);
		} catch (Exception e) {
			log.debug("建索引跳过（可能已存在）: {} -> {}", sql, e.getMessage());
		}
	}
}

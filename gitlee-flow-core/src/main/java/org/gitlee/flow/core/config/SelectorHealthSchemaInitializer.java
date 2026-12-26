package org.gitlee.flow.core.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 选择器健康检查表幂等建表（与 SchemaInitializer 同风格，独立文件避免并行改动冲突）：
 * MySQL 8 与 H2 MySQL 兼容模式均可执行，ddl-auto=none 时也能自动建好。
 * 建表/建索引失败只告警不阻断启动。
 */
@Component
@Order(1)
public class SelectorHealthSchemaInitializer implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(SelectorHealthSchemaInitializer.class);

	private final JdbcTemplate jdbcTemplate;

	public SelectorHealthSchemaInitializer(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	@Override
	public void run(ApplicationArguments args) {
		exec("create table if not exists sp_selector_health_record ("
				+ "id varchar(32) not null, flow_id varchar(64), flow_name varchar(128), "
				+ "node_id varchar(64), node_name varchar(128), selector varchar(512), "
				+ "selector_type varchar(16), url varchar(1024), match_count int, "
				+ "baseline_count int, status varchar(16), message varchar(1024), "
				+ "trigger_type varchar(16), alert_record_id varchar(32), create_date datetime, "
				+ "primary key (id))");
		execQuiet("create index idx_sel_health_flow_time on sp_selector_health_record (flow_id, create_date)");
		execQuiet("create index idx_sel_health_status_time on sp_selector_health_record (status, create_date)");
	}

	private void exec(String sql) {
		try {
			jdbcTemplate.execute(sql);
		} catch (Exception e) {
			log.warn("选择器健康检查自动建表失败（可手工建表）: {} -> {}", sql, e.getMessage());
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

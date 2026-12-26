package org.gitlee.flow.core.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * AI 配置表幂等建表（与 SelectorHealthSchemaInitializer 同风格，独立文件避免并行改动冲突）：
 * MySQL 8 与 H2 MySQL 兼容模式均可执行，ddl-auto=none 时也能自动建好。
 * 建表失败只告警不阻断启动。
 */
@Component
@Order(2)
public class AiSchemaInitializer implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(AiSchemaInitializer.class);

	private final JdbcTemplate jdbcTemplate;

	public AiSchemaInitializer(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	@Override
	public void run(ApplicationArguments args) {
		exec("create table if not exists sp_ai_config ("
				+ "id varchar(32) not null, enabled boolean, provider varchar(64), "
				+ "base_url varchar(512), model varchar(128), api_key_cipher longtext, "
				+ "timeout_ms int, update_date datetime, "
				+ "primary key (id))");
	}

	private void exec(String sql) {
		try {
			jdbcTemplate.execute(sql);
		} catch (Exception e) {
			log.warn("AI 配置自动建表失败（可手工建表）: {} -> {}", sql, e.getMessage());
		}
	}
}

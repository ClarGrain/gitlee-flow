package org.gitlee.flow.core.config;
import org.slf4j.*;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
/** 第二批新表幂等建表（凭据库/域名限速），MySQL8 与 H2 MySQL 兼容模式均可；失败只告警。独立文件避免改 SchemaInitializer。 */
@Component @Order(1)
public class Batch2SchemaInitializer implements ApplicationRunner {
    private static final Logger log=LoggerFactory.getLogger(Batch2SchemaInitializer.class);
    private final JdbcTemplate jdbc;
    public Batch2SchemaInitializer(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public void run(ApplicationArguments args){
        exec("create table if not exists sp_credential (id varchar(32) not null, name varchar(128), type varchar(16), domain varchar(255), secret_cipher longtext, expires_at datetime, enabled char(1) default '1', remark varchar(512), create_date datetime, update_date datetime, primary key (id))");
        execQuiet("create unique index uk_credential_name on sp_credential (name)");
        exec("create table if not exists sp_domain_rate (id varchar(32) not null, domain varchar(255), qps double, interval_ms bigint, enabled char(1) default '1', remark varchar(512), create_date datetime, update_date datetime, primary key (id))");
        execQuiet("create unique index uk_domain_rate_domain on sp_domain_rate (domain)");
        // 凭据探活字段（存量表补列）
        execQuiet("alter table sp_credential add column probe_url varchar(512)");
        execQuiet("alter table sp_credential add column probe_keyword varchar(255)");
        execQuiet("alter table sp_credential add column last_probe_at datetime");
        execQuiet("alter table sp_credential add column last_probe_status varchar(16)");
        // 探活连续失败计数（熔断）+ 凭据绑定确认（允许引用的流程名）
        execQuiet("alter table sp_credential add column probe_fail_count int");
        execQuiet("alter table sp_credential add column allowed_flows varchar(1024)");
        // 参数运行历史（原参数重跑）+ 试跑临时集（可转正式）
        exec("create table if not exists sp_run_history (id varchar(32) not null, flow_id varchar(64), flow_name varchar(128), params_json longtext, run_limit int, trial char(1) default '0', create_date datetime, primary key (id))");
        execQuiet("create index idx_run_history_flow on sp_run_history (flow_id, create_date)");
        exec("create table if not exists sp_trial_result (id varchar(32) not null, flow_id varchar(64), flow_name varchar(128), params_json longtext, outputs_json longtext, output_count int, status varchar(16) default 'TEMP', create_date datetime, promote_date datetime, primary key (id))");
        execQuiet("create index idx_trial_flow on sp_trial_result (flow_id, create_date)");
    }
    private void exec(String sql){try{jdbc.execute(sql);}catch(Exception e){log.warn("自动建表失败: {} -> {}",sql,e.getMessage());}}
    private void execQuiet(String sql){try{jdbc.execute(sql);}catch(Exception e){log.debug("建索引跳过: {}",e.getMessage());}}
}

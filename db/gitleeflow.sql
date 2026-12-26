-- MySQL 8.x 初始化脚本
SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS=0;

DROP TABLE IF EXISTS `sp_flow`;
CREATE TABLE `sp_flow` (
  `id` varchar(32) NOT NULL,
  `name` varchar(64) DEFAULT NULL,
  `xml` longtext,
  `cron` varchar(255) DEFAULT NULL,
  `enabled` char(1) DEFAULT '0',
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `last_execute_time` datetime DEFAULT NULL,
  `next_execute_time` datetime DEFAULT NULL,
  `execute_count` int DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO `sp_flow` VALUES ('b45fb98d2a564c23ba623a377d5e12e9', '爬取码云GVP', '<mxGraphModel>\n  <root>\n    <mxCell id=\"0\">\n      <JsonProperty as=\"data\">\n        {&quot;flowName&quot;:&quot;爬取码云GVP&quot;,&quot;threadCount&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"1\" parent=\"0\"/>\n    <mxCell id=\"2\" value=\"开始\" style=\"start\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"80\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;shape&quot;:&quot;start&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"5\" value=\"抓取GVP列表\" style=\"request\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"180\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;抓取GVP列表&quot;,&quot;loopVariableName&quot;:&quot;&quot;,&quot;sleep&quot;:&quot;&quot;,&quot;timeout&quot;:&quot;30000&quot;,&quot;response-charset&quot;:&quot;&quot;,&quot;method&quot;:&quot;GET&quot;,&quot;body-type&quot;:&quot;none&quot;,&quot;body-content-type&quot;:&quot;text/plain&quot;,&quot;loopCount&quot;:&quot;&quot;,&quot;url&quot;:&quot;https://gitee.com/gvp/all&quot;,&quot;proxy&quot;:&quot;&quot;,&quot;request-body&quot;:[&quot;&quot;],&quot;follow-redirect&quot;:&quot;1&quot;,&quot;header-name&quot;:[&quot;User-Agent&quot;],&quot;header-value&quot;:[&quot;Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36&quot;],&quot;shape&quot;:&quot;request&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"6\" value=\"\" parent=\"1\" source=\"2\" target=\"5\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"7\" value=\"提取项目名、地址、描述\" style=\"variable\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"330\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;提取项目名、地址、描述&quot;,&quot;loopVariableName&quot;:&quot;&quot;,&quot;variable-name&quot;:[&quot;projectUrls&quot;,&quot;projectNames&quot;,&quot;projectDescs&quot;],&quot;loopCount&quot;:&quot;&quot;,&quot;variable-value&quot;:[&quot;${extract.selectors(resp.html,&#x27;.categorical-project-card &gt; a&#x27;,&#x27;attr&#x27;,&#x27;href&#x27;)}&quot;,&quot;${extract.selectors(resp.html,&#x27;.categorical-project-card .project-name&#x27;,&#x27;text&#x27;)}&quot;,&quot;${extract.selectors(resp.html,&#x27;.categorical-project-card .project-description&#x27;,&#x27;text&#x27;)}&quot;],&quot;shape&quot;:&quot;variable&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"8\" value=\"\" parent=\"1\" source=\"5\" target=\"7\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"14\" value=\"输出\" style=\"output\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"480\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;输出&quot;,&quot;loopVariableName&quot;:&quot;projectIndex&quot;,&quot;loopCount&quot;:&quot;10&quot;,&quot;output-name&quot;:[&quot;项目名&quot;,&quot;项目地址&quot;,&quot;项目描述&quot;],&quot;output-value&quot;:[&quot;${projectNames[projectIndex]}&quot;,&quot;https://gitee.com${projectUrls[projectIndex]}&quot;,&quot;${projectDescs[projectIndex]}&quot;],&quot;shape&quot;:&quot;output&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"15\" value=\"\" parent=\"1\" source=\"7\" target=\"14\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n  </root>\n</mxGraphModel>\n', null, '0', '2019-08-22 13:46:54', null, null, null);
INSERT INTO `sp_flow` VALUES ('f0a67f17ee1a498a9b2f4ca30556f3c3', '抓取每日菜价', '<mxGraphModel>\n  <root>\n    <mxCell id=\"0\">\n      <JsonProperty as=\"data\">\n        {&quot;flowName&quot;:&quot;抓取每日菜价&quot;,&quot;threadCount&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"1\" parent=\"0\"/>\n    <mxCell id=\"2\" value=\"开始\" style=\"start\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"80\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;shape&quot;:&quot;start&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"3\" value=\"开始抓取\" style=\"request\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"219.83334350585938\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;开始抓取&quot;,&quot;loopVariableName&quot;:&quot;&quot;,&quot;sleep&quot;:&quot;&quot;,&quot;timeout&quot;:&quot;&quot;,&quot;response-charset&quot;:&quot;&quot;,&quot;method&quot;:&quot;GET&quot;,&quot;body-type&quot;:&quot;none&quot;,&quot;body-content-type&quot;:&quot;text/plain&quot;,&quot;loopCount&quot;:&quot;&quot;,&quot;url&quot;:&quot;http://www.beijingprice.cn:8086/price/priceToday/PageLoad/LoadPrice?jsoncallback=1&quot;,&quot;proxy&quot;:&quot;&quot;,&quot;request-body&quot;:[&quot;&quot;],&quot;follow-redirect&quot;:&quot;1&quot;,&quot;shape&quot;:&quot;request&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"4\" value=\"\" parent=\"1\" source=\"2\" target=\"3\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"5\" value=\"解析JSON\" style=\"variable\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"350\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;解析JSON&quot;,&quot;loopVariableName&quot;:&quot;&quot;,&quot;variable-name&quot;:[&quot;jsonstr&quot;,&quot;jsondata&quot;,&quot;data&quot;],&quot;loopCount&quot;:&quot;&quot;,&quot;variable-value&quot;:[&quot;${string.substring(resp.html,2,resp.html.length()-1)}&quot;,&quot;${json.parse(jsonstr)}&quot;,&quot;${extract.jsonpath(jsondata[0],&#39;data&#39;)}&quot;],&quot;shape&quot;:&quot;variable&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"6\" value=\"\" parent=\"1\" source=\"3\" target=\"5\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"7\" value=\"输出\" style=\"output\" parent=\"1\" vertex=\"1\">\n      <mxGeometry x=\"480.16668701171875\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;输出&quot;,&quot;loopVariableName&quot;:&quot;i&quot;,&quot;output-name&quot;:[&quot;菜名&quot;,&quot;菜价&quot;,&quot;单位&quot;],&quot;loopCount&quot;:&quot;${list.length(data)}&quot;,&quot;output-value&quot;:[&quot;${data[i].ItemName}&quot;,&quot;${data[i].Price04}&quot;,&quot;${data[i].ItemUnit}&quot;],&quot;shape&quot;:&quot;output&quot;}\n      </JsonProperty>\n    </mxCell>\n    <mxCell id=\"8\" value=\"\" parent=\"1\" source=\"5\" target=\"7\" edge=\"1\">\n      <mxGeometry relative=\"1\" as=\"geometry\"/>\n      <JsonProperty as=\"data\">\n        {&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;&quot;}\n      </JsonProperty>\n    </mxCell>\n  </root>\n</mxGraphModel>\n', null, '0', '2019-08-22 13:48:22', null, null, null);

DROP TABLE IF EXISTS `sp_datasource`;
CREATE TABLE `sp_datasource` (
  `id` varchar(32) NOT NULL,
  `name` varchar(255) DEFAULT NULL,
  `driver_class_name` varchar(255) DEFAULT NULL,
  `jdbc_url` varchar(255) DEFAULT NULL,
  `username` varchar(64) DEFAULT NULL,
  `password` varchar(32) DEFAULT NULL,
  `create_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
-- 执行历史（每次流程执行一行：定时/手动/REST/编辑器测试）
DROP TABLE IF EXISTS `sp_execution_record`;
CREATE TABLE `sp_execution_record` (
  `id` varchar(32) NOT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `flow_name` varchar(128) DEFAULT NULL,
  `trigger_type` varchar(16) DEFAULT NULL COMMENT 'SCHEDULED/MANUAL/REST/TEST/RESUME',
  `status` varchar(32) DEFAULT NULL COMMENT 'RUNNING/SUCCESS/FAILED/PARTIALLY_SUCCEEDED',
  `start_time` datetime DEFAULT NULL,
  `end_time` datetime DEFAULT NULL,
  `duration_ms` bigint DEFAULT NULL,
  `output_count` int DEFAULT NULL,
  `error_message` text,
  `quality_json` longtext COMMENT '输出数据质量报告JSON',
  `failure_category` varchar(32) DEFAULT NULL COMMENT '失败归因分类',
  `snapshot_html` longtext COMMENT '失败页面快照',
  `node_timings_json` longtext COMMENT '节点耗时瀑布JSON',
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_exec_flow_time` (`flow_id`, `start_time`),
  KEY `idx_exec_status_time` (`status`, `start_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
-- 存量库补宽（旧 status varchar(16) 装不下 PARTIALLY_SUCCEEDED；新库已是 32，重复执行无害，
-- SchemaInitializer 启动时也会自动补宽）
ALTER TABLE `sp_execution_record` MODIFY COLUMN `status` varchar(32) DEFAULT NULL COMMENT 'RUNNING/SUCCESS/FAILED/PARTIALLY_SUCCEEDED';

-- 全局代理池（enabled='1' 参与轮换，与 gitlee.proxy.pool 配置合并）
DROP TABLE IF EXISTS `sp_proxy`;
CREATE TABLE `sp_proxy` (
  `id` varchar(32) NOT NULL,
  `host` varchar(255) DEFAULT NULL,
  `port` int DEFAULT NULL,
  `protocol` varchar(16) DEFAULT 'http' COMMENT 'http/https/socks5',
  `username` varchar(128) DEFAULT NULL,
  `password` varchar(255) DEFAULT NULL,
  `enabled` char(1) DEFAULT '1',
  `remark` varchar(255) DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_proxy_enabled` (`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 增量采集去重库（scope 隔离，key_hash 唯一）
DROP TABLE IF EXISTS `sp_dedup_record`;
CREATE TABLE `sp_dedup_record` (
  `id` varchar(32) NOT NULL,
  `scope` varchar(128) DEFAULT NULL,
  `key_hash` varchar(64) NOT NULL,
  `key_value` varchar(512) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `hit_count` int DEFAULT 1,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `update_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dedup_key_hash` (`key_hash`),
  KEY `idx_dedup_scope` (`scope`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 流程版本（每次保存自动留版，回滚也留版）
DROP TABLE IF EXISTS `sp_flow_version`;
CREATE TABLE `sp_flow_version` (
  `id` varchar(32) NOT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `version_no` int DEFAULT NULL,
  `name` varchar(128) DEFAULT NULL,
  `xml` longtext,
  `cron` varchar(255) DEFAULT NULL,
  `remark` varchar(512) DEFAULT NULL,
  `created_by` varchar(64) DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_flow_version` (`flow_id`,`version_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 多用户（role: admin/editor/viewer；密码 PBKDF2 哈希）
DROP TABLE IF EXISTS `sp_user`;
CREATE TABLE `sp_user` (
  `id` varchar(32) NOT NULL,
  `username` varchar(64) NOT NULL,
  `password_hash` varchar(255) DEFAULT NULL,
  `role` varchar(16) DEFAULT 'viewer',
  `enabled` char(1) DEFAULT '1',
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `last_login` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 操作审计
DROP TABLE IF EXISTS `sp_audit_log`;
CREATE TABLE `sp_audit_log` (
  `id` varchar(32) NOT NULL,
  `username` varchar(64) DEFAULT NULL,
  `action` varchar(128) DEFAULT NULL,
  `target` varchar(255) DEFAULT NULL,
  `detail` varchar(512) DEFAULT NULL,
  `ip` varchar(64) DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_audit_time` (`create_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 告警中心：规则（flow_id 为空=全部流程；type FAILURE_RATE 失败率% / CONSECUTIVE_FAILURES 连续失败次数）
DROP TABLE IF EXISTS `sp_alert_rule`;
CREATE TABLE `sp_alert_rule` (
  `id` varchar(32) NOT NULL,
  `name` varchar(128) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL COMMENT '空=全部流程',
  `type` varchar(32) DEFAULT NULL COMMENT 'FAILURE_RATE/CONSECUTIVE_FAILURES',
  `threshold` double DEFAULT NULL COMMENT '失败率%或连续次数',
  `window_minutes` int DEFAULT NULL,
  `min_samples` int DEFAULT NULL,
  `webhook_url` varchar(512) DEFAULT NULL,
  `enabled` char(1) DEFAULT '1',
  `cooldown_minutes` int DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_alert_rule_enabled` (`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 告警记录（status OPEN/ACK；notified 1=webhook通知成功 0=未通知/失败）
DROP TABLE IF EXISTS `sp_alert_record`;
CREATE TABLE `sp_alert_record` (
  `id` varchar(32) NOT NULL,
  `rule_id` varchar(32) DEFAULT NULL,
  `rule_name` varchar(128) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `flow_name` varchar(128) DEFAULT NULL,
  `level` varchar(16) DEFAULT NULL COMMENT 'WARN/CRITICAL',
  `message` varchar(1024) DEFAULT NULL,
  `status` varchar(16) DEFAULT 'OPEN' COMMENT 'OPEN/ACK',
  `notified` char(1) DEFAULT '0',
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_alert_record_status_time` (`status`, `create_date`),
  KEY `idx_alert_record_rule_flow_time` (`rule_id`, `flow_id`, `create_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 断点续爬 checkpoint（失败/停止时保存快照，续跑租约防双跑）
DROP TABLE IF EXISTS `sp_execution_checkpoint`;
CREATE TABLE `sp_execution_checkpoint` (
  `id` varchar(32) NOT NULL,
  `execution_id` varchar(32) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `flow_name` varchar(128) DEFAULT NULL,
  `flow_xml` longtext,
  `status` varchar(16) DEFAULT NULL COMMENT 'READY/CONSUMED',
  `failed_node_id` varchar(64) DEFAULT NULL,
  `failed_node_name` varchar(128) DEFAULT NULL,
  `variables_json` longtext,
  `completed_nodes_json` longtext,
  `loop_progress_json` longtext,
  `cursor_json` longtext COMMENT '游标(循环进度)',
  `success_count` int DEFAULT NULL,
  `failure_count` int DEFAULT NULL,
  `failed_queue_json` longtext,
  `lease_owner` varchar(64) DEFAULT NULL,
  `lease_until` datetime DEFAULT NULL,
  `lease_version` bigint DEFAULT 0 COMMENT '租约 fencing token',
  `error_message` text,
  `failure_category` varchar(32) DEFAULT NULL,
  `status_code` int DEFAULT NULL,
  `snapshot_html` longtext,
  `resumed_execution_id` varchar(32) DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `update_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_checkpoint_execution` (`execution_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 执行输出落库（数据出口：JSON/CSV/JSONL 查询，写入幂等键唯一）
DROP TABLE IF EXISTS `sp_execution_output`;
CREATE TABLE `sp_execution_output` (
  `id` varchar(32) NOT NULL,
  `execution_id` varchar(32) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `node_id` varchar(64) DEFAULT NULL,
  `node_name` varchar(128) DEFAULT NULL,
  `row_index` int DEFAULT NULL,
  `data_json` longtext,
  `idempotency_key` varchar(96) DEFAULT NULL COMMENT 'executionId:rowIndex',
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_output_idempotency` (`idempotency_key`),
  KEY `idx_output_execution` (`execution_id`,`row_index`),
  KEY `idx_output_flow_time` (`flow_id`,`create_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 只读 API Key（只存 SHA-256 哈希，可禁用/轮换/限速）
DROP TABLE IF EXISTS `sp_api_key`;
CREATE TABLE `sp_api_key` (
  `id` varchar(32) NOT NULL,
  `name` varchar(128) DEFAULT NULL,
  `key_hash` varchar(64) DEFAULT NULL,
  `enabled` char(1) DEFAULT '1',
  `rate_limit_per_min` int DEFAULT 60,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `last_used_date` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_api_key_hash` (`key_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 异步导出任务（签名链接过期下载）
DROP TABLE IF EXISTS `sp_export_task`;
CREATE TABLE `sp_export_task` (
  `id` varchar(32) NOT NULL,
  `execution_id` varchar(32) DEFAULT NULL,
  `flow_id` varchar(64) DEFAULT NULL,
  `format` varchar(16) DEFAULT NULL COMMENT 'csv/json/jsonl',
  `status` varchar(16) DEFAULT NULL COMMENT 'PENDING/RUNNING/DONE/FAILED',
  `content` longtext,
  `row_count` int DEFAULT NULL,
  `error_message` varchar(512) DEFAULT NULL,
  `expires_at` datetime DEFAULT NULL,
  `create_date` datetime DEFAULT CURRENT_TIMESTAMP,
  `update_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- AI 配置（单例 id=default；provider=local 或未配齐时走本地规则，否则 OpenAI 兼容 LLM；api_key_cipher 为加密密文，永不回显）
DROP TABLE IF EXISTS `sp_ai_config`;
CREATE TABLE `sp_ai_config` (
  `id` varchar(32) NOT NULL COMMENT '单例固定 default',
  `enabled` tinyint(1) DEFAULT 0 COMMENT '是否启用 LLM',
  `provider` varchar(64) DEFAULT 'local' COMMENT 'local=本地规则，其余按 OpenAI 兼容协议',
  `base_url` varchar(512) DEFAULT NULL COMMENT '如 https://api.openai.com/v1',
  `model` varchar(128) DEFAULT NULL,
  `api_key_cipher` longtext COMMENT 'API Key 密文（CredentialCrypto），永不回显',
  `timeout_ms` int DEFAULT 30000,
  `update_date` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

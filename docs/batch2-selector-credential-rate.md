# 第二批：选择器测试 / 登录态 / 参数化试跑 / 域名限速

## 4 选择器测试框
编辑器工具栏「选择器测试」打开右侧面板：URL（服务端抓取）或粘贴 HTML + CSS/XPath，
300ms 防抖自动测试，匹配数红（0）/绿（>0），预览前 3 条，标注来源（URL 抓取/粘贴 HTML），
高亮片段（sandbox iframe）、候选选择器（点击填入）、稳定性评分（id/class/层级深度/nth 扣分）。
接口：`POST /gitlee/selector/test {url?,html?,selector,type?,limit?}`。

## 5 登录态管理（三层检测）
- 凭据库「登录态与限速」页（credentials.html）：Cookie/Session/Header，AES-256-GCM 加密存储，
  密钥环境变量 `GF_CREDENTIAL_KEY`（或配置 `gitlee.credential.key`；未设置 fail-closed 拒绝加解密，
  无内置密钥；显式 `GF_CREDENTIAL_ALLOW_DEV_KEY=true` 才用进程内随机临时密钥）。
  密钥轮换：旧密钥放 `GF_CREDENTIAL_KEY_PREVIOUS`（逗号分隔可多把），密文 v2 带 keyId 指纹，
  旧密文可解并在保存/使用时自动重加密到新密钥，迁移完移除旧密钥。列表脱敏，接口不回显明文/密文。
- 绑定确认：凭据可设「允许引用的流程」名单（allowedFlows，* =显式共享，空=未绑定兼容放行，
  `gitlee.credential.require-binding=true` 时未绑定一律拒绝）；名单外流程引用直接报错。
  凭据 domain 非空时登录态只发往该域/子域，异域引用拒绝。
- 节点引用：请求/渲染/JSON API 节点属性 `credential`=凭据名称（root 全局为默认值，编辑器有下拉提示）。
- 过期：`expiresAt` + 提前 `gitlee.credential.expiry-warn-days`（默认 7）天提醒；
  仪表盘/告警中心横幅 + 落告警中心（rule_id=credential-expiry，去重）。
- 三层检测：①被动——用了凭据（或 `auth-check=1`）的响应判 401/跳转登录页/登录文案/登录表单，
  命中停流程并告警（credential-auth）；②主动探活——凭据配置 probeUrl/probeKeyword，
  `POST /gitlee/credentials/probe?id=`；③运行前拦截——禁用/过期/探活连续失败达阈值（默认 3，`gitlee.credential.probe-fail-threshold`）熔断的凭据引用报错；单次失败/探活请求异常（unknown）不拦截，熔断冷却（默认 30 分钟）后自动恢复，探活成功清零计数。
- 导出不带登录态：见下。

## 6 参数化运行 + 小样本试跑
- `POST /gitlee/run-params {id,params,limit,trial,async}`：params 覆盖变量；
  limit 截断循环次数与输出条数；trial 默认 limit=10 同步返回输出预览。
- 参数 schema：root 属性 `param-schema` JSON 数组 `[{name,type,required,default,description}]`
  （type: string/number/double/boolean），运行前校验/补默认/类型转换；列表弹窗自动渲染表单。
  `GET /gitlee/param-schema?id=`
- 历史原参数重跑：每次参数运行落 `sp_run_history`，`GET /gitlee/run-history?flowId=`、
  `POST /gitlee/run-rerun {historyId,async}`，弹窗可直接重跑。
- 试跑临时集转正式：试跑输出落 `sp_trial_result`（TEMP），`POST /gitlee/trials/promote?trialId=` 转 FORMAL。
- 列表页每行「参数运行」弹窗：schema 表单 + 历史 + key=value/JSON 参数 + limit + 试跑 10 条 + robots 检查。

## 导入/导出（schemaVersion=2）
导出 JSON 含 `schemaVersion:2, credentialRefs, sensitiveScrubbed, exportedAt`；
只带 credentialRef，显式 Cookie/Authorization 等敏感头值、password/secret/token 属性、代理密码导出时清空。
导入前预览 `POST /gitlee/import/preview`：节点统计、凭据引用是否存在、敏感残留警告、cron 合法性；
列表页导入先预览确认。schemaVersion>2 拒绝导入。

## 8 合规限速 / robots / 代理健康
- 默认域名限速 1 req/s（`gitlee.rate.default-qps`，0=不限，localhost 豁免），
  单域名并发上限 2（`gitlee.rate.max-concurrency-per-domain`），请求前等待。
- 公平调度：同域名多流程共享限速/并发名额时按流程最少服务优先（同数 FIFO），单流程洪泛不饿死其他流程。
- 域名配置（sp_domain_rate，QPS/间隔取更严格者，支持 *.example.com）与节点
  `rate-qps`/`rate-interval-ms` 可加严；管理页维护，接口 `/gitlee/rate-limits*`。
- 429 降速：响应 429 后该域名退避（Retry-After 优先，默认 60s）且惩罚间隔翻倍（上限 60s），成功后清除惩罚。
- 总量上限：单次运行请求上限默认 5000（root `max-requests` 或参数 `__maxRequests`），超限停流程。
- robots：`GET /gitlee/robots/check?url=`（UA 分组、最长匹配、Crawl-delay，缓存 10 分钟）；
  编辑器面板/运行弹窗可检查，节点 `robots-check=1` 请求前日志提示；只提示不拦截。
- 代理池健康：`GET /gitlee/proxies/health`、`POST /gitlee/proxies/health/check`（TCP 探测，进程内状态），管理页展示。
- UA 默认主流浏览器模板为既有功能（header-template），未改动。

## 新表（启动自动建，MySQL8/H2 MySQL 模式）
`sp_credential`、`sp_domain_rate`、`sp_run_history`、`sp_trial_result`（Batch2SchemaInitializer）。

# gitlee-flow

可视化爬虫流程编排平台。拖拽节点画出抓取流程，无需编写爬虫代码，即可完成网页/API 请求、数据提取与清洗、条件循环、结果输出、文件导出、Webhook 通知与定时调度，并有仪表盘、告警中心、数据质量报告与运行记录全程可观测，还可通过插件机制扩展函数与节点。

## 界面预览

仪表盘、流程编辑器、爬虫列表、函数库动态预览：

![界面动态预览](docs/images/preview.gif)

## 功能矩阵

| 能力 | 说明 |
| --- | --- |
| 可视化编排 | 14 种节点拖拽连线，节点搜索、快捷键、撤销/重做、复制粘贴、框选多选、Ctrl+D 复制节点、空画布引导 |
| 仪表盘 | 流程/数据源/今日执行/成功率统计，近 7 天趋势，失败 TOP，最近执行，告警卡片 |
| 请求节点 | 网页抓取，代理池轮换、反爬请求头模板、超时与重定向控制 |
| JSON API 节点 | JSON 请求体、JSONPath 提取、HTTP 错误即失败 |
| 浏览器渲染节点 | JS 动态页面抓取：Playwright 真浏览器（可插拔驱动）/ http 静态兜底，等待选择器、滚动懒加载，结果同 resp 变量 |
| 增量去重节点 | 已采记录库（sp_dedup_record）过滤旧数据，skip/update 策略，只放行新数据 |
| 落库 upsert | 执行 SQL 节点 upsert 类型：主键冲突自动更新其余列 |
| 失败重试 | 任意节点 retry-count / retry-interval-ms，指数退避 |
| 数据清洗节点 | trim/去重/过滤空值/排序/截取等多行操作流水线 |
| 文件导出节点 | 采集结果导出 CSV（RFC4180 转义）/ JSON |
| Webhook 节点 | 抓取后回调通知，GET/POST、自定义请求头、超时控制 |
| 表达式引擎 | 142 个内置函数，CSS 选择器、XPath、JSONPath、字符串/列表/日期处理 |
| 函数库文档 | 站内函数库页，按分组搜索，含说明与示例 |
| 定时调度 | Quartz Cron，启停、最近触发时间预览、执行次数统计 |
| 运行记录 | 每次执行落库：触发方式、状态、耗时、输出行数、失败原因、成功率；详情含数据质量报告 |
| 流程管理 | 搜索/状态筛选、复制、JSON 导入导出、示例模板库 9 个（docs/templates，站内 templates.html 一键导入） |
| 数据源 | 多数据源管理，结果可执行 SQL 落库 |
| 版本管理 | 每次保存自动留版，版本列表/对比摘要/一键回滚（回滚也留版） |
| 多用户权限 | 登录 + admin/editor/viewer 三角色，PBKDF2 密码哈希，操作审计日志 |
| 告警中心 | 失败率阈值/连续失败规则，告警记录确认，Webhook 通知，冷却防重复；页面 alerts.html，API /alerts/* |
| 数据质量报告 | 执行后自动统计行数/字段数/重复率/空值率/字段分布 top 值，运行记录详情查看 |
| 实时进度 | 测试运行节点高亮，变量实时查看（WebSocket nodeStart/nodeEnd/nodeError 事件） |
| 单节点调试 | 编辑器选中单个节点单独试跑，只看该节点输入/输出变量，不必整流程重跑，改选择器/表达式后快速验证 |
| Checkpoint 断点续跑 | 长流程执行中保存检查点（已完成节点与变量快照），失败/中断后从检查点续跑，不重复抓取已完成部分 |
| 数据出口 API | 流程结构化输出可开启数据出口，外部系统通过 API 拉取最新结果（令牌鉴权），不必等文件导出/落库 |
| 选择器测试 | 编辑器内对目标页面/HTML 即时测试 CSS/XPath 选择器，显示匹配数与命中预览，保存前先验证（POST /gitlee/selector/test） |
| 登录态管理 | 凭据/登录会话加密保存、脱敏列表、到期提醒并落告警中心（credentials.html，API /gitlee/credentials*）；失效时健康检查 0 匹配告警提示重新登录 |
| 参数化试跑 | 流程变量可作参数（如 keyword/page），试跑时传参覆盖默认值并可限量/异步，同一流程多组参数验证，不改流程定义（POST /gitlee/run-params） |
| 限速与 robots | 按域名限速（QPS/间隔，/gitlee/rate-limits*）；robots.txt 检查提示（GET /gitlee/robots/check，不拦截由人工判断）；代理池健康检查（/gitlee/proxies/health*） |
| 选择器健康检查 | 定时/手动检查各流程选择器匹配数，与历史基线对比，0 匹配/骤降进告警中心待人工确认（不自动改流程）；页面 selector-health.html，API /selector-health/*，历史落 sp_selector_health_record |
| AI 助手 | 自然语言生成流程（编辑器「AI 生成」：预览模式/节点链/说明/警告，人工确认后才加载画布）、选择器修复建议、数据清洗建议、失败诊断、AI 处理节点（文本分类/摘要/字段提取）；大模型在 AI 中心（ai.html）配置，未配置密钥时本地规则兜底，AI 结果建议人工确认后再保存/运行（API /ai/*） |
| 移动监控 | mobile.html：状态/告警/启停，自动刷新，手机上随时盯流程 |
| 插件机制 | ServiceLoader 加载 FunctionExecutor/ShapeExecutor/FunctionExtension，META-INF/services 注册，GET /gitlee/plugins 查看 |
| 性能配置 | gitlee.execution.max-threads 执行线程数、Druid 连接池参数、流式输出 |
| CI | GitHub Actions：push/PR 自动 Maven 构建测试 + Docker 镜像构建（可选推 GHCR） |
| 部署 | Docker Compose 一条命令（应用 + MySQL 8），健康检查 |

## 节点手册

| 节点 | 用途 | 关键配置 |
| --- | --- | --- |
| 开始抓取 | HTTP 请求抓取页面 | url、method、header、proxy、timeout |
| JSON API | 调用接口并提取字段 | url、body、extract-path（JSONPath） |
| 定义变量 | 表达式赋值/提取 | variable-name / variable-value |
| 数据清洗 | 集合清洗流水线 | transform-source / operations / target |
| 输出 | 页面查看结果 | output-name / output-value，可循环 |
| 执行 SQL | 结果落库 | 数据源 + SQL 模板 |
| 执行函数 | 任意表达式 | 函数表达式 |
| 子流程 | 调用其他流程 | 目标流程 |
| 文件导出 | 导出 CSV/JSON | export-source / format / path |
| Webhook | 回调通知 | webhook-url / method / body / headers |
| 浏览器渲染 | JS 动态页抓取 | render-url / render-driver / render-wait-selector / render-scroll-times |
| 增量去重 | 只放行新数据 | dedup-source / dedup-key-field / dedup-scope / dedup-strategy |
| AI 处理 | 文本分类/摘要/字段提取 | ai-mode（classify/summarize/extract）/ ai-source / ai-prompt / ai-categories / ai-fields / ai-target；无密钥时本地规则兜底 |


节点通用能力（本轮新增）：请求/渲染节点可复用**登录态**会话并设置**限速/robots** 策略；含选择器的节点可在编辑器用**选择器测试**即时看匹配数；任意节点可**单节点调试**；长流程开启 **checkpoint** 后失败可断点续跑；流程变量支持**参数化试跑**传参覆盖；输出节点结果可开启**数据出口 API** 供外部系统拉取。选择器长期有效性由**选择器健康检查**定时监控（见功能矩阵）。**AI 处理**节点做文本分类/摘要/字段提取，编辑器「AI 生成」可由自然语言生成整条流程；未配置大模型密钥时本地规则兜底，生成结果人工确认后再加载/保存。
清洗操作支持：`trim`、`upper`、`lower`、`distinct`、`filterNotBlank`、`filterNotNull`、`sort`、`sortDesc`、`reverse`、`limit:N`、`skip:N`，每行一个。

## 示例模板库

`docs/templates/` 下 9 个可直接导入的流程：新闻列表采集、JSON 接口采集、价格监控通知、导出 CSV 报表、分页循环采集、动态渲染增量采集，以及本轮新增的登录态采集（登录态+健康检查）、参数化试跑（参数化+单节点调试）、数据出口 API（结构化输出+出口拉取）。站内「示例模板」页（templates.html）一键导入（API `GET /templates`、`POST /templates/import?file=`，导入为停用状态），也可继续在列表页「导入流程」选文件导入；模板说明与同步约定见 [docs/templates/README.md](docs/templates/README.md)。初始化脚本另内置「爬取码云GVP」「抓取每日菜价」两个示例。

## 页面清单

| 页面 | 说明 |
| --- | --- |
| 仪表盘 | 统计卡片、近 7 天趋势、失败 TOP、最近执行、告警卡片 |
| 流程编辑器 | 拖拽编排，撤销/重做、复制粘贴、框选、Ctrl+D 复制节点；测试运行节点高亮、变量实时查看；「AI 生成」自然语言建流程，人工确认后加载画布 |
| AI 中心（ai.html） | 大模型配置与 AI 能力入口：生成流程、选择器修复建议、数据清洗建议、失败诊断（API /ai/*）；未配置密钥时本地规则兜底，结果建议人工确认 |
| 流程列表 | 搜索/状态筛选、复制、JSON 导入导出、版本管理、启停调度 |
| 函数库 | 142 个内置函数按分组搜索，含说明与示例 |
| 告警中心（alerts.html） | 失败率阈值/连续失败规则配置、告警记录确认、Webhook 通知与冷却设置（API /alerts/*） |
| 选择器健康（selector-health.html） | 流程选择器概览、立即检查全部/单个、检查历史（匹配数/基线/状态筛选），异常告警到告警中心确认（API /selector-health/*） |
| 示例模板（templates.html） | 9 个示例流程卡片，一键导入为停用流程（API /templates、/templates/import） |
| 移动监控（mobile.html） | 状态/告警/启停，自动刷新，适配手机查看 |
| 运行记录 | 执行历史与详情，含数据质量报告（行数/字段数/重复率/空值率/字段分布 top 值） |
| 数据源 / 用户管理 / 审计日志 | 多数据源管理；admin/editor/viewer 三角色与操作审计 |

## 插件扩展

通过 Java SPI（ServiceLoader）加载外部插件，无需改平台源码：实现 `FunctionExecutor` 新增表达式函数、实现 `FunctionExtension` 给变量加链式方法、实现 `ShapeExecutor` 新增流程节点，在插件 jar 的 `META-INF/services/` 注册后放入 classpath 重启即可，`GET /gitlee/plugins` 查看加载结果（同名时 Spring bean 优先）。详细说明与示例代码见 [docs/plugin-development.md](docs/plugin-development.md)。

## 架构

```
浏览器（Layui + mxGraph 编辑器 / 仪表盘 / 告警中心 / 移动监控 / 函数库）
        │ HTTP / WebSocket（实时日志）
Spring Boot 3.5（控制器 · 统一异常 · 参数校验）
        │
流程引擎（节点执行器 · 表达式引擎 · Quartz 调度 · 代理池 · 插件加载）
        │
MySQL 8（流程 / 数据源 / 执行记录 / 代理）
```

## 技术栈

- Java 17 / Spring Boot 3.5
- Spring Data JPA + MySQL
- Quartz 定时调度
- 前端：Layui + mxGraph 流程图编辑器

## 项目结构

```
gitlee-flow
├── gitlee-flow-api    # 模型、上下文、执行器接口与工具函数
├── gitlee-flow-core   # 流程引擎、表达式解析、定时任务、数据持久化
├── gitlee-flow-web    # Web 入口、控制器与可视化编辑器前端
└── db                 # 数据库初始化脚本
```

Java 包名：`org.gitlee.flow`

## 快速开始

### 环境要求

- JDK 17
- Maven 3.x
- MySQL 8.0+（驱动 mysql-connector-j 8.4.0）

### 1. 初始化数据库

```bash
mysql -u root -p -e "CREATE DATABASE gitleeflow DEFAULT CHARACTER SET utf8mb4;"
mysql -u root -p gitleeflow < db/gitleeflow.sql
```

### 2. 配置环境变量

数据库连接通过环境变量注入，不写死在配置文件里：

| 环境变量 | 说明 | 默认值 |
| --- | --- | --- |
| `DB_URL` | JDBC 连接串 | `jdbc:mysql://localhost:3306/gitleeflow?...` |
| `DB_USERNAME` | 数据库用户名 | `root` |
| `DB_PASSWORD` | 数据库密码 | 空 |

### 3. 构建与运行

```bash
mvn clean package -DskipTests
java -jar gitlee-flow-web/target/gitlee-flow.jar
```

启动后访问 http://localhost:8088 即可打开流程编辑器。

## Docker 部署

无需本地安装 JDK / Maven / MySQL，一条命令启动应用 + MySQL 8：

```bash
docker compose up -d --build
```

启动后访问 http://localhost:8088 。首次启动时 MySQL 会自动执行 `db/gitleeflow.sql`
初始化表结构与示例流程（「爬取码云GVP」「抓取每日菜价」），数据保存在 Docker
数据卷 `gitlee-flow-mysql-data` 中，重启不丢失。

常用操作：

```bash
docker compose ps            # 查看状态（含健康检查）
docker compose logs -f app   # 查看应用日志
docker compose down          # 停止（保留数据卷）
docker compose down -v       # 停止并删除数据卷，下次启动会重新初始化
```

可通过同目录 `.env` 文件或环境变量覆盖配置：

| 变量 | 说明 | 默认值 |
| --- | --- | --- |
| `DB_PASSWORD` | MySQL root 密码（应用与数据库共用） | `gitleeflow` |
| `DB_USERNAME` | 应用连接数据库的用户名 | `root` |
| `APP_PORT` | 应用映射到宿主机的端口 | `8088` |
| `MYSQL_PORT` | MySQL 映射到宿主机的端口 | `3306` |
| `JAVA_OPTS` | JVM 参数 | `-Xms256m -Xmx512m` |

注意：

- 生产环境请务必修改 `DB_PASSWORD`，且修改后已有数据卷中的 root 密码不会随之
  变更，需同步在 MySQL 内改密或删除数据卷重新初始化。
- `DB_USERNAME` 默认使用 root；如改用其他账号，需先在 MySQL 中创建该账号并授权
  `gitleeflow` 库。
- 初始化脚本只在数据卷为空时执行一次；更新示例流程后想让已有部署生效，需手动
  导入 `db/gitleeflow.sql` 或 `docker compose down -v` 后重新启动。
- 只想单独构建应用镜像：`docker build -t gitlee-flow .`，运行时通过
  `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` 环境变量指向已有 MySQL。

## 配置说明

主要配置位于 `gitlee-flow-web/src/main/resources/application.properties`：

| 配置项 | 说明 | 默认值 |
| --- | --- | --- |
| `server.port` | 服务端口 | `8088` |
| `gitlee.job.enable` | 是否启用定时调度 | `false` |
| `spring.datasource.*` | 数据源配置，支持环境变量覆盖（见上表） | — |
| `gitlee.selector-health.enabled` | 选择器健康定时检查开关（手动检查不受影响） | `true` |
| `gitlee.selector-health.interval-minutes` | 定时检查间隔（分钟） | `360` |
| `gitlee.selector-health.drop-ratio` | 骤降判定跌幅阈值（0~1，基线>=5 时生效） | `0.5` |
| `gitlee.selector-health.cooldown-minutes` | 同流程同选择器告警冷却（分钟），期内复用未确认告警 | `360` |
| `gitlee.execution.max-threads` | 流程执行线程池最大线程数，并发流程多时调大、目标站限流时调小 | 见配置文件 |
| `spring.datasource.druid.initial-size` | Druid 连接池初始连接数 | 见配置文件 |
| `spring.datasource.druid.min-idle` | Druid 连接池最小空闲连接数 | 见配置文件 |
| `spring.datasource.druid.max-active` | Druid 连接池最大活跃连接数，应与执行线程数、MySQL `max_connections` 匹配 | 见配置文件 |
| `spring.datasource.druid.max-wait` | 获取连接最长等待时间（毫秒），超时抛异常 | 见配置文件 |

流式输出：大批量结果以流式方式输出/导出，边产出边写出，避免全量载入内存；
单次数据量很大时仍建议配合分页循环、增量去重与文件导出节点控制规模，并按
`gitlee.execution.max-threads` 与连接池 `max-active` 的配比观察数据库压力。

## License

Apache License 2.0

## 账号与权限

鉴权默认开启。首次启动自动创建管理员：默认 `admin / admin123`，可用环境变量 `GF_ADMIN_USERNAME` / `GF_ADMIN_PASSWORD` 预置，登录后请尽快在「用户管理」改密。角色：`admin` 管理员（管用户、看审计）、`editor` 可编辑运行、`viewer` 只读。演示/内网可关闭鉴权：`GF_AUTH_ENABLED=false`。所有写操作记入「审计日志」。

流程版本：每次保存自动留版，列表页「版本」可看历史、与当前对比、一键回滚（回滚记为新版本）。

CI：`.github/workflows/ci.yml`，push/PR 到 master 自动构建测试并上传 jar；Docker 镜像默认只构建，仓库变量 `GF_PUSH_IMAGE=true` 时推送 GHCR。

## FAQ

**JS 动态页面抓不到数据？** 用浏览器渲染节点。真渲染需在 classpath 加入 `com.microsoft.playwright:playwright` 并执行 `playwright install chromium`，节点 render-driver 选 playwright（或全局 `gitlee.render.driver=playwright`）；未安装时自动回退 http 静态抓取并在日志提示，不执行 JS。

**重复采集怎么避免？** 提取后接增量去重节点（skip 只放行新数据），落库用执行 SQL 的 upsert 类型并填主键列，冲突自动更新。

**抓取失败怎么办？** 先看运行记录的失败原因；常见是目标站反爬——换请求头模板、加代理池、降低频率。

**流程怎么备份/迁移？** 列表页「导出」得到 JSON，另一实例「导入流程」即可还原。

**定时任务没跑？** 确认流程已启用且 `gitlee.job.enable=true`，Cron 表达式保存时会校验合法性。

**数据能导出吗？** 用文件导出节点写 CSV/JSON，或执行 SQL 节点落库。

**表达式怎么写？** 打开站内「函数库」页搜索，142 个函数都有说明和示例。

**流程老失败怎么第一时间知道？** 在告警中心（alerts.html）配失败率阈值或连续失败规则，触发后 Webhook 通知并生成告警记录，冷却时间内不重复发；仪表盘也有告警卡片。

**采回来的数据质量怎么样？** 每次执行后自动生成数据质量报告（行数/字段数/重复率/空值率/字段分布 top 值），在运行记录详情里看。

**手机上能盯流程吗？** 打开 mobile.html 移动监控页，可看状态与告警、启停流程，页面自动刷新。

**能自己加函数或节点吗？** 可以，走插件机制：实现对应接口、META-INF/services 注册、jar 放 classpath 重启，详见 [docs/plugin-development.md](docs/plugin-development.md)。

**改了一个选择器，怎么快速验证？** 用编辑器「选择器测试」对目标页即时看匹配数与命中预览；或选中提取节点「单节点调试」只跑该节点看输出变量，不必整流程重跑。

**长流程跑到一半失败，要从头再来吗？** 开启 checkpoint 后执行中保存检查点，失败/中断可从检查点续跑，已抓取部分不重复请求。

**采集结果怎么给外部系统用？** 开启「数据出口 API」后外部系统凭令牌拉取流程最新结构化输出；也可继续用文件导出 CSV/JSON 或执行 SQL 落库。

**需要登录才能看的页面怎么采？** 在登录态管理保存/刷新会话，请求/渲染节点复用；模板「07-登录态采集」可一键导入改 Cookie。登录态失效时选择器健康检查会出现 0 匹配告警。

**同一流程换关键词/页码怎么试？** 用参数化试跑传参覆盖流程变量默认值（如 keyword、page），不改流程定义；模板「08-参数化试跑」是现成示例。

**抓太快被封怎么办？** 给节点/流程设置限速（请求间隔/并发）并遵守目标站 robots.txt；再配合请求头模板与代理池。

**页面改版导致选择器失效，怎么第一时间知道？** 选择器健康检查（selector-health.html）定时统计各流程选择器匹配数，0 匹配或较历史基线骤降（默认跌幅>=50%）生成告警进告警中心，人工确认后到编辑器修复——健康检查不会自动改流程。URL 含参数的流程会记为跳过，请用参数化试跑/选择器测试人工验证；渲染节点按静态 HTML 检查，JS 渲染后才出现的元素请结合选择器测试判断。


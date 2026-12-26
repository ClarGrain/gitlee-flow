# gitlee-flow

可视化爬虫流程编排平台。用拖拽节点的方式画出抓取流程，无需编写爬虫代码，即可完成网页请求、数据提取、条件循环、结果输出与定时调度。

## 功能特性

- **可视化编排**：请求、变量、输出、条件、循环等节点拖拽连线，所见即所得
- **表达式引擎**：内置函数库，支持 CSS 选择器提取、JSONPath、字符串与列表处理
- **多数据源输出**：结果可写入 MySQL 等数据源，也可直接在页面查看
- **定时调度**：基于 Quartz 的 Cron 定时执行，支持启停与最近触发时间预览
- **实时日志**：WebSocket 推送执行日志，运行过程一目了然
- **代码提示**：编辑器内函数与变量自动补全

## 界面预览

**流程列表**：管理爬虫流程，支持启停、Cron 调度与手动运行。

![流程列表](docs/images/beauty-list.png)

**流程编辑器**：拖拽节点连线编排抓取流程，右侧配置节点属性。

![流程编辑器](docs/images/beauty-editor.png)

**数据源管理**：维护 MySQL 等数据源连接，抓取结果可直接落库。

![数据源管理](docs/images/beauty-datasource.png)

**运行记录**：查看每次执行的触发方式、状态、耗时与失败原因，统计成功率。

![运行记录](docs/images/beauty-history.png)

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

- `server.port`：服务端口，默认 `8088`
- `gitlee.job.enable`：是否启用定时调度，默认 `false`
- `spring.datasource.*`：数据源配置，支持环境变量覆盖（见上表）

## License

Apache License 2.0

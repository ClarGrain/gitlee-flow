# gitlee-flow

可视化爬虫流程编排平台。用拖拽节点的方式画出抓取流程，无需编写爬虫代码，即可完成网页请求、数据提取、条件循环、结果输出与定时调度。

## 功能特性

- **可视化编排**：请求、变量、输出、条件、循环等节点拖拽连线，所见即所得
- **表达式引擎**：内置函数库，支持 CSS 选择器提取、JSONPath、字符串与列表处理
- **多数据源输出**：结果可写入 MySQL 等数据源，也可直接在页面查看
- **定时调度**：基于 Quartz 的 Cron 定时执行，支持启停与最近触发时间预览
- **实时日志**：WebSocket 推送执行日志，运行过程一目了然
- **代码提示**：编辑器内函数与变量自动补全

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

## 配置说明

主要配置位于 `gitlee-flow-web/src/main/resources/application.properties`：

- `server.port`：服务端口，默认 `8088`
- `gitlee.job.enable`：是否启用定时调度，默认 `false`
- `spring.datasource.*`：数据源配置，支持环境变量覆盖（见上表）

## License

Apache License 2.0

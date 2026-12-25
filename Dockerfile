# syntax=docker/dockerfile:1

# ---- 构建阶段：JDK 17 + Maven 打包 ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

# 先拷贝 pom 预下载依赖，利用层缓存（源码变更时不必重新拉依赖）
COPY pom.xml ./
COPY gitlee-flow-api/pom.xml gitlee-flow-api/
COPY gitlee-flow-core/pom.xml gitlee-flow-core/
COPY gitlee-flow-web/pom.xml gitlee-flow-web/
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q dependency:go-offline -DskipTests || true

COPY gitlee-flow-api/src gitlee-flow-api/src
COPY gitlee-flow-core/src gitlee-flow-core/src
COPY gitlee-flow-web/src gitlee-flow-web/src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B clean package -DskipTests

# ---- 运行阶段：仅 JRE 17 ----
FROM eclipse-temurin:17-jre
WORKDIR /app

# curl 供健康检查使用；以非 root 用户运行
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --home /app --shell /usr/sbin/nologin app \
 && chown app:app /app

COPY --from=build --chown=app:app /build/gitlee-flow-web/target/gitlee-flow.jar /app/gitlee-flow.jar

USER app
EXPOSE 8088

# 数据库连接通过环境变量注入（见 docker-compose.yml / README）
ENV DB_URL="jdbc:mysql://localhost:3306/gitleeflow?useSSL=false&allowPublicKeyRetrieval=true&useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai" \
    DB_USERNAME=root \
    DB_PASSWORD="" \
    JAVA_OPTS=""

HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8088/ > /dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/gitlee-flow.jar"]

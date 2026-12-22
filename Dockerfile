# syntax=docker/dockerfile:1
#
# 咸鱼云 AI 助手微服务镜像：sfc-ai-service（HTTP 8091）
#
# ⚠️ 构建上下文必须是【仓库根目录】。本模块依赖根 reactor 里的共享库
#    （sfc-common / sfc-common-data / sfc-auth / sfc-local-registry-client / sfc-remote-client），
#    所以构建阶段用 `-pl :sfc-ai-service -am` 在根 reactor 内解析，而不是单独构建 microservices/。
#
# 构建（在仓库根目录执行）：
#   docker build -f microservices/sfc-ai-service/Dockerfile -t saltedfishcloud/sfc-ai-service:latest .
#
# 数据与运行前置：
#   · 本服务使用 PostgreSQL 保存全部会话与业务数据：对话记忆由 Spring AI Session 持久化到
#     AI_SESSION / AI_SESSION_INDEX / AI_SESSION_EVENT，会话目录/标题/uid/updateAt 仍在
#     ai_conversation；不再使用 SQLite，也没有 /data 数据卷。请先准备可访问的 PostgreSQL
#     （推荐根目录 docker-compose-microservice-full.yml 的 ai-pgsql：已注入 SFC_AI_DB_*、
#     等待其 healthy，并与 sfc-ai-service 同在 nacos 网络）。
#   · 启动时应用自动执行 Spring AI 的 PostgreSQL schema 脚本（initialize-schema=always、
#     continue-on-error=false），并由 JPA ddl-auto=update 维护业务表；数据库账号需有建表权限。
#     如由 DBA 预建表/关闭自动建表，请按 application.yml 中 spring.ai.session.repository.jdbc.*
#     对应的环境变量覆盖（设为 never）。
#   · 应用自行初始化的表（无需在镜像内执行 SQL 脚本）：AI_SESSION、AI_SESSION_INDEX、
#     AI_SESSION_EVENT（PostgreSQL 未加引号的表名折叠为小写）以及 ai_conversation 等 JPA 表。
#   · 旧 ai_chat_memory 不再读写，不迁移也不自动删除；旧版的 SQLite ai.db 数据同样不迁移。
#
# 单独运行（服务发现/数据库参数全部走环境变量，无需修改 application.yml；以下为示例）：
#   docker run -d --name sfc-ai-service --network sfc-ai-net -p 8091:8091 \
#     -e SFC_AI_DB_URL=jdbc:postgresql://ai-pgsql:5432/postgres \
#     -e SFC_AI_DB_USERNAME=postgres \
#     -e SFC_AI_DB_PASSWORD=<与所连 PostgreSQL 一致的密码> \
#     -e SFC_INTERNAL_KEY=<与 core 一致的共享密钥，至少 32 字符> \
#     -e SFC_LOCAL_REGISTRY_ADDR=host.docker.internal:8087 \
#     -e SFC_LOCAL_REGISTRY_PASSWORD=<与 core 的 spring.cloud.sfc-local.registry.password 一致> \
#     saltedfishcloud/sfc-ai-service:latest
#   --network 需与 PostgreSQL 容器同网络，或把 SFC_AI_DB_URL 指向可路由的 host/IP；
#   完整 compose 使用 nacos 网络 + 服务名 ai-pgsql，容器启动时不要写 localhost。
#   改用 Nacos 注册中心：
#     -e SFC_LOCAL_ENABLED=false -e NACOS_ENABLED=true -e NACOS_SERVER_ADDR=<nacos 地址>:8848

# ============================== 构建阶段 ==============================
FROM maven:3.9.11-amazoncorretto-25-al2023 AS build
# 国内网络可换成镜像仓库地址，例如 https://maven.aliyun.com/repository/public
ARG MAVEN_MIRROR_URL=https://repo.maven.apache.org/maven2
WORKDIR /build
COPY . /build
RUN --mount=type=cache,target=/root/.m2 \
    set -eux; \
    printf '%s\n' \
        '<?xml version="1.0" encoding="UTF-8"?>' \
        '<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"' \
        '          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"' \
        '          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0 https://maven.apache.org/xsd/settings-1.0.0.xsd">' \
        '    <mirrors>' \
        '        <mirror>' \
        '            <id>build-mirror</id>' \
        '            <mirrorOf>*</mirrorOf>' \
        '            <name>Build Mirror</name>' \
        "            <url>${MAVEN_MIRROR_URL}</url>" \
        '        </mirror>' \
        '    </mirrors>' \
        '</settings>' \
        > /tmp/maven-settings.xml; \
    mvn -B -s /tmp/maven-settings.xml -pl :sfc-ai-service -am -DskipTests package; \
    cp microservices/sfc-ai-service/target/sfc-ai-service-*.jar /build/app.jar

# ============================== 运行阶段 ==============================
FROM amazoncorretto:25-al2023
WORKDIR /app

# 健康检查与排障依赖 curl：基础镜像不保证自带，显式安装（约 5MB）
RUN dnf install -y curl-minimal && dnf clean all

ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Dfile.encoding=UTF-8"

COPY --from=build /build/app.jar /app/app.jar

# 不再声明 /data 数据卷：数据持久化在外部 PostgreSQL（compose 的 ai-pgsql 将
# ./data/ai/pgsql 挂载到数据库容器的 /var/lib/postgresql，由数据库容器负责持久化）。
EXPOSE 8091

# 存活探针：命中静态资源即说明 HTTP 服务已就绪（本服务未引入 actuator，故不用 /actuator/health）。
# 该探针不校验数据库连通性；数据库就绪由 compose 的 ai-pgsql healthcheck 与启动期 schema 初始化保证。
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8091/static/index.umd.js || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

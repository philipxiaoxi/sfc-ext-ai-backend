<h1 align="center">sfc-ai-service / 咸鱼云 AI 助手微服务</h1>

<p align="center">
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="MIT License" />
  </a>
</p>

<p align="center">
  WebSocket 流式对话 + 多模型/多提供商管理 + Spring AI Session 会话记忆 —— 独立微服务形态
</p>

---

## 概述

本项目提供咸鱼云的 AI 助手后端能力：基于 **WebSocket** 的流式 AI 对话、LLM 提供商/模型的 REST CRUD 管理，
以及基于 **Spring AI 2.1.1 Session + PostgreSQL** 的对话记忆与会话历史。

> **形态说明**：本项目原为宿主插件 `sfc-ext/sfc-ext-ai`（以 jar 形态被 `sfc-core` 加载，复用宿主容器与
> 数据源）。现已迁为 `microservices/` 下的**独立微服务**：独立进程（端口 `8091`）、不继承宿主根 pom、
> 零宿主依赖（只依赖 `com.sfc.cloud:*` 共享库与 `sfc-remote-client`）。
>
> | | 插件期 | 现在（微服务） |
> |---|---|---|
> | 形态 | `sfc-core` 内的插件 jar | 独立进程，端口 `8091` |
> | 父 POM | `sfc-ext`（继承宿主根 pom） | `microservices`（**不继承**宿主根 pom） |
> | 宿主依赖 | `sfc-core` (provided) + 宿主实现类 | **零宿主依赖**，只用 `com.sfc.cloud:*` 共享库 |
> | 数据源 | 复用宿主的 `xyy.db`（MySQL） | **独立 PostgreSQL**（本服务自己的库；见[数据库](#数据库与-schema-初始化)） |
> | 对话记忆 | 自研 `ChatMemory` + `ai_chat_memory` 表 | **Spring AI Session** 事件日志（`AI_SESSION*` 表） |
> | 身份来源 | 宿主 Spring Security 上下文 | 网关注入的 `X-Sfc-Uid` 信任头 |
> | 网盘操作 | 直接调宿主 `DiskFileSystem` | 经 `sfc-remote-client`（Feign）回调 `sfc-core` |
> | 对外入口 | 宿主进程 | `sfc-gateway`（前端走 `/api/service/sfc-ai-service/ai/**`，经 RewritePath 转发到服务内 `/api/ai/**`） |
> | 插件装配 | `AutoConfiguration.imports` 自动配置 | 该文件已删除；`AiAutoConfiguration` 以显式 `@Import` 清单装配（启动类同包组件扫描加载） |
>
> `src/main/resources/plugin-info.json`、`config-properties.json` 仍保留在仓库中（供本服务
> `MetaController` 的 `/api/meta/pluginInfo` 与注册中心 metadata 使用），但 core 已不会把它们当插件加载。
>
> **前端影响**见 [`docs/frontend-adaptation-checklist.md`](docs/frontend-adaptation-checklist.md)；当前迁移**未改变**
> 对外 REST/WS 字段契约。

## 前置要求

- Java 25+、Maven 3.9+
- 咸鱼云后端仓库（本项目位于其 `microservices/sfc-ai-service` 目录下，是**独立 git 仓库**）
- **PostgreSQL**（必需）：用于 Spring AI Session 与业务表。推荐直接使用根
  `docker-compose-microservice-full.yml` 中的 `ai-pgsql` 服务（`postgres:18.7-alpine3.23`）；
  手动运行时保证库可达且账号具备建表权限
- 运行时依赖：注册中心（默认 local 注册中心的 `sfc-core:8087`，或 Nacos `8848`）、`sfc-core`、`sfc-gateway`
- `SFC_INTERNAL_KEY` 与 `sfc-core` 保持一致（AI 服务调 core 内部接口要用）

## 构建与测试

构建（**必须从仓库根做单次 reactor 构建**，因为共享库 `sfc-common` / `sfc-common-data` 在根目录而不在本目录的 reactor 内）：

```bash
# 全量
mvn clean package -DskipTests

# 只构建微服务侧（含本服务）
mvn package -DskipTests -pl :sfc-ai-service -am
```

⚠️ 不要单独对 `microservices/pom.xml` 构建：共享库不在它的 reactor 里，会从本地仓库解析到**旧快照**。

Docker 镜像（构建上下文必须是仓库根）：

```bash
docker build -f microservices/sfc-ai-service/Dockerfile -t saltedfishcloud/sfc-ai-service:latest .
```

测试说明：

- 当前模块**未包含自动化单元测试源码与测试依赖**（`src/test` 为空），`mvn -pl :sfc-ai-service -am test`
  只执行构建生命周期，不会验证记忆链路；改动本模块后请至少执行一次 `mvn -pl :sfc-ai-service -am -DskipTests package`
  确认编译，并按下文“冒烟验证清单”验证数据库/会话行为。
- 需要自动验证时，可准备独立 PostgreSQL 测试库与 mock LLM，启动服务后用 WebSocket/REST 黑盒脚本覆盖
  “首聊建目录 → 工具调用 → STOP 补偿 → 历史重建”等关键路径（这类测试脚本不随本模块提交）。
- 根 compose 不启动整套服务也可只校验语法与变量解析（需提供 `NACOS_PASSWORD`、`SFC_INTERNAL_KEY`、`SFC_JWT_SECRET`）：

  ```bash
  docker compose -f docker-compose-microservice-full.yml config --quiet
  ```

### 冒烟验证清单（部署/联调前建议执行）

1. PostgreSQL 可达，应用启动日志中 `spring.ai.session.repository.jdbc.initialize-schema=always` 生效，
   且没有 DDL 异常（默认 `continue-on-error=false`，DDL 失败会直接启动失败）。
2. 库中存在 `ai_session`、`ai_session_index`、`ai_session_event`（以及业务表 `ai_conversation`）。
3. WebSocket 走通一次带工具调用的 CHAT：`AI_SESSION_EVENT` 中出现 `MESSAGE` 的 USER → ASSISTANT(toolCalls)
   → TOOL → ASSISTANT 顺序；服务内 `GET /api/ai/conversation/messages`（经网关为
   `/api/service/sfc-ai-service/ai/conversation/messages`）能重建 `role=ai` / `role=tool` 条目。
4. 旧 `ai_chat_memory` 表不再被读写；旧 SQLite `ai.db` 不参与运行。

## 运行

### 直接运行 jar

```bash
# 数据库（示例：本机 PostgreSQL；compose 里是 ai-pgsql 服务名）
export SFC_AI_DB_URL='jdbc:postgresql://localhost:5432/postgres'
export SFC_AI_DB_USERNAME='postgres'
export SFC_AI_DB_PASSWORD='test'
# AI 服务调 core 的 /api/internal/** 需要与 core 同一份密钥，否则内部接口一律 403（fail-closed）
export SFC_INTERNAL_KEY='<core 的 sfc.internal.key 值>'

java -jar target/sfc-ai-service-1.0.0.jar
```

- 默认连接本机 `localhost:5432/postgres`、`postgres/test`；启动时自动初始化 Session 表（见下一节）。
- 默认走 local 注册中心（`SFC_LOCAL_REGISTRY_ADDR=localhost:8087`）；改走 Nacos 时设置
  `SFC_LOCAL_ENABLED=false`、`NACOS_ENABLED=true`、`NACOS_SERVER_ADDR=<host>:8848`（及账号密码）。
- 启动顺序建议：**PostgreSQL → Nacos（或 core 内置注册中心）→ sfc-core → sfc-ai-service → sfc-gateway**。

### 完整 compose 运行

根目录 `docker-compose-microservice-full.yml` 会同时编排 `ai-pgsql` 与 `sfc-ai-service`：

- `sfc-ai-service` `depends_on`：`nacos` healthy + `ai-pgsql` healthy；启动时等待数据库就绪后再初始化 Session 表。
- `SFC_AI_DB_URL` 默认 `jdbc:postgresql://ai-pgsql:5432/postgres`；`SFC_AI_DB_USERNAME` / `SFC_AI_DB_PASSWORD`
  默认 `postgres` / `test`，与 `ai-pgsql` 的 `POSTGRES_USER/PASSWORD/DB` 共用同一组 `SFC_AI_DB_*` 变量。
- 数据卷：`ai-pgsql` 将 `./data/ai/pgsql` 挂载到 `/var/lib/postgresql`（**AI 服务容器不再挂载 `/data`**）。
- 网络：`sfc-ai-service` 只接 `nacos` 网络；`ai-pgsql` 同时接 `nacos`（供 AI 服务用服务名直连）与
  `xyy-backend-net`（数据网络归属）。`sfc-ai-service` 保持单网络，避免双网卡时 Nacos 注册 IP 选到网关不可达的网络。
- 生产环境务必在 `.env` 覆盖 `SFC_AI_DB_PASSWORD`（默认 `test` 仅用于本地）；PostgreSQL 数据卷首次初始化后
  再改 `POSTGRES_*` 不会生效，需清空 `./data/ai/pgsql` 或手工改库。

> 单独的 `docker run` 示例与网络/数据库前置说明见 [`Dockerfile`](Dockerfile) 顶部注释。
> 根 `docker-compose.yml` 只编排单机 core（MySQL/Redis），**不包含**本服务，无需配置 AI 数据库。

### WebSocket 与 REST 入口

| 能力 | 服务内路径（直连/联调） | 经网关路径（浏览器/前端） |
|---|---|---|
| WebSocket 流式对话 | `/api/ai/wschat` | `/api/service/sfc-ai-service/ai/wschat` |
| 对话记录（目录列表 / 历史消息） | `/api/ai/conversation/*` | `/api/service/sfc-ai-service/ai/conversation/*` |
| LLM 提供商管理 | `/api/ai/provider/list\|get\|save\|delete` | `/api/service/sfc-ai-service/ai/provider/list\|get\|save\|delete` |
| 模型管理 | `/api/ai/model/list\|get\|save\|delete` | `/api/service/sfc-ai-service/ai/model/list\|get\|save\|delete` |
| 适配器 | `/api/ai/adapter/*` | `/api/service/sfc-ai-service/ai/adapter/*` |
| 查询 | `/api/ai/query/*` | `/api/service/sfc-ai-service/ai/query/*` |
| 敏感工具调用记录 | `/api/ai/sensitiveToolCall/*` | `/api/service/sfc-ai-service/ai/sensitiveToolCall/*` |

> **路径口径（重要）**：`/api/ai/**` 是服务自身（8091）的路径。`sfc-gateway` 的服务发现动态路由为
> `/api/service/{serviceId}/**`，经 `RewritePath` 还原为 `/api/{remaining}`：以本服务为例，
> 前端 `/api/service/sfc-ai-service/ai/**` → 网关转发 `/api/ai/**`。因此**前端必须使用**
> `/api/service/sfc-ai-service/ai/...`（WS 为 `/api/service/sfc-ai-service/ai/wschat`）；
> 不要把 `/api/ai/**` 当作经网关地址直接请求（它不匹配该动态路由，会落到 core 的兜底路由，而 core 已不再加载 AI 插件），
> 也不要把 `/api/service/...` 当作直连 8091 的路径。本文架构/协议章节里直接写的 `/api/ai/...` 均指服务内路径。
>
> 对外**只经网关**访问；服务本身只允许内网/本机暴露，且**不要**由前端自行发送 `X-Sfc-Uid`（那是网关注入的信任头）。

---

## 数据库与 Schema 初始化

本服务使用**自己的 PostgreSQL 数据库**（默认 compose 服务 `ai-pgsql` 的 `postgres` 库），与宿主 MySQL `xyy` 完全分离。

| 表 | 维护方 | 用途 |
|---|---|---|
| `AI_SESSION`、`AI_SESSION_INDEX`、`AI_SESSION_EVENT`（PG 中默认小写 `ai_session` 等） | Spring AI Session JDBC（`initialize-schema=always` 自动执行官方 `schema-postgresql.sql`） | 会话头、metadata 索引、**追加式消息事件日志**（对话记忆的真相源） |
| `ai_conversation` | JPA（`ddl-auto=update`） | 会话目录：`conversationId`、`title`、`uid`、`createAt`、`updateAt` |
| LLM 提供商/模型、敏感工具调用记录等其他 JPA 表 | JPA（`ddl-auto=update`） | 业务配置与审计（不在本次记忆迁移范围） |

启动初始化分工：

- **`spring.ai.session.repository.jdbc.initialize-schema=always` 是必需的**：外部 PostgreSQL 不在 Boot 的
  嵌入式库判定里，默认 `embedded` 不会建表。可用 `SFC_AI_SESSION_INITIALIZE_SCHEMA` 覆盖；由 DBA 预建官方
  DDL 后可设 `never`。
- `continue-on-error=false`（默认）：DDL 失败立即终止启动，不把问题拖到首次对话；可用
  `SFC_AI_SESSION_CONTINUE_ON_ERROR` 覆盖。
- Hibernate `ddl-auto=update` **只建/改 JPA 业务表**，不会创建或修改 `AI_SESSION*`。
- 官方 DDL 使用 `IF NOT EXISTS`；多实例同时启动仍可能存在 PG 并发 DDL 竞态，生产建议统一预建并设 `never`。

### 环境变量速查

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `SFC_AI_DB_URL` | `jdbc:postgresql://localhost:5432/postgres`（compose：`jdbc:postgresql://ai-pgsql:5432/postgres`） | PostgreSQL JDBC URL；**容器内不能用 localhost**。compose 未显式覆盖时按 `SFC_AI_DB_NAME` 拼出 |
| `SFC_AI_DB_USERNAME` | `postgres` | 数据库账号；compose 中同时作为 `ai-pgsql` 的 `POSTGRES_USER` |
| `SFC_AI_DB_PASSWORD` | `test` | 数据库密码；compose 中同时作为 `ai-pgsql` 的 `POSTGRES_PASSWORD`；生产必须覆盖 |
| `SFC_AI_DB_NAME` | `postgres` | **仅 compose 使用**：`ai-pgsql` 的 `POSTGRES_DB`，并用于拼默认 `SFC_AI_DB_URL`；应用本身只读 `SFC_AI_DB_URL` |
| `SFC_AI_SESSION_TIME_TO_LIVE` | `60d` | Spring AI Session TTL（只影响新建 Session 的 `expires_at`，不续期） |
| `SFC_AI_SESSION_INITIALIZE_SCHEMA` | `always` | `spring.ai.session.repository.jdbc.initialize-schema`：`always` 自动建 `AI_SESSION*` 表；DBA 预建后可设 `never` |
| `SFC_AI_SESSION_CONTINUE_ON_ERROR` | `false` | DDL 失败是否继续启动；默认快速失败 |
| `SFC_LOCAL_ENABLED` / `SFC_LOCAL_REGISTRY_ADDR` / `SFC_LOCAL_REGISTRY_PASSWORD` | `true` / `localhost:8087` / `114514` | 默认 local 注册中心（compose 改用 Nacos） |
| `NACOS_ENABLED` / `NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD` | `false` / `127.0.0.1:8848` / 空 / 空 | 可选 Nacos 注册中心（compose 已配置） |
| `SFC_INTERNAL_KEY` | 空 | 内部接口共享密钥；必须与 `sfc-core` 的 `sfc.internal.key` 一致 |
| `SFC_AI_ATTACHMENT_STORAGE_DOMAIN` | `ai_chat` | 直接送入模型的附件使用的 core `AttachStorage` 存储域；由 AI 服务通过通用外部注册接口声明 |
| `SFC_AI_ATTACHMENT_IMAGE_MAX_PER_TURN` | `4` | 每个用户轮次最多新增的图片数（显式附图与工具读图合计） |
| `SFC_AI_ATTACHMENT_IMAGE_MAX_SINGLE_BYTES` | `10485760` | 单张图片最大原始字节数（10 MiB） |
| `SFC_AI_ATTACHMENT_IMAGE_MAX_TOTAL_BYTES` | `20971520` | 每个用户轮次新增图片的合计最大原始字节数（20 MiB） |
| `SFC_AI_BASE64_MAX_SOURCE_BYTES` | `8192` | 独立转码工具直接返回 Base64 正文时的最大源字节数（文本按 UTF-8 字节、文件按实际读取字节）；存盘工具与 HTTP 引用不受此限制 |
| `SFC_AI_HTTP_ALLOW_PRIVATE_NETWORK` | `false` | HTTP 抓取工具是否允许请求私网 / 环回 / 链路本地等受限地址（管理员也不豁免） |
| `SFC_AI_HTTP_TEXT_MAX_BYTES` | `8192` | 取文本模式响应体上限（解压后字节数） |
| `SFC_AI_HTTP_QUERY_MAX_URL_BYTES` | `8192` | 使用 `queryParams` 构造请求时最终 URL 的字节上限 |
| `SFC_AI_HTTP_UPLOAD_MAX_BYTES` | `1073741824` | multipart 上传与单次请求全部 Base64 文件引用展开的源字节总量上限（1 GiB） |
| `SFC_AI_HTTP_DOWNLOAD_MAX_BYTES` | `1073741824` | 存盘模式单个响应体上限（1 GiB） |
| `SFC_AI_HTTP_CONNECT_TIMEOUT` | `10s` | HTTP 抓取工具建立连接超时 |
| `SFC_AI_HTTP_IDLE_TIMEOUT` | `30s` | HTTP 抓取工具单次读写空闲超时 |
| `SFC_AI_HTTP_TEXT_TIMEOUT` | `60s` | 无文件上传的取文本请求总超时 |
| `SFC_AI_HTTP_UPLOAD_TIMEOUT` | `900s` | 包含网盘文件上传或 Base64 文件引用展开的 HTTP 请求总超时；Base64 存盘在编码阶段与上传前校验同一预算 |
| `SFC_AI_HTTP_DOWNLOAD_TIMEOUT` | `900s` | 存盘模式接收响应的总超时 |
| `SFC_AI_HTTP_TEMP_DIR` | 空 | HTTP 存盘与 Base64 存盘工具的临时文件目录；留空使用 `java.io.tmpdir` |

> `spring.ai.session.allow-system-messages=false` 固定写在 `application.yml`；compaction（20 轮触发 / 保留 10 轮 /
> 异步）当前为 `ChatClientService` 代码常量，均**不是**环境变量。

### 图片附件与读图

- 模型需在 `inputModalities` 中声明 `image`，并且当前适配器实际支持图片序列化，才可接收图片或启用读图工具。OpenAI 兼容适配器与 DeepSeek 适配器都使用 Spring AI OpenAI 兼容多模态客户端。
- 用户可在对话框中显式附加图片：从公共/私人网盘选择，或本地上传（仅登录用户可上传，归属上传者，首次发送时绑定会话）。AI 也可调用只读工具 `read_netdisk_image` 读取当前用户有权访问的网盘图片。
- 所有直接送入模型的图片都会复制或上传到 `sfc.ai.attachment.storage-domain` 指定的 core `AttachStorage` 存储域（默认 `ai_chat`）。该存储域的 ID、名称和描述由 AI 服务拥有，服务通过 core 通用外部注册接口幂等注册；core 将外部定义持久化到自己的数据库，不再包含 AI 专属注册代码。AI 服务启动时尽力注册（失败不阻断启动），每次实际访问 AttachStorage 前确保注册成功，失败不缓存并允许后续重试。AI 服务在 `ai_attachment` 表维护附件 ID、上传者、所属会话、MIME、字节数与存储路径，`conversationId` 已建索引并预留按会话查询能力。附件当前永久保留、不自动清理。
- Spring AI Session 只保存附件引用元数据，不保存媒体字节；每次模型调用前由 `MediaMessageHydrator` 按引用从 AttachStorage 装配 `Media`。图片会留在活动上下文中直到压缩淘汰，历史页与模型上下文读取同一份不可变附件。
- 每个用户轮次显式附图和工具读图合计最多 4 张、单图不超过 10 MiB、合计不超过 20 MiB；原图直传，不缩放/转码。按文件内容魔数识别 JPEG、PNG、WebP、GIF，其他格式拒绝。允许只发图片不写正文。
- 当前会话活动上下文含图片时，后端拒绝切换到不支持图片的模型继续对话；需要新开会话或继续使用支持图片的模型。正文与附件接口分别为 `POST /api/ai/attachment/upload`（multipart 字段 `file`）和 `GET /api/ai/attachment/content?attachmentId=`。

### 内建 Base64 工具

`tool/Base64Tools` 与 `tool/Base64SaveTools` 提供四个不标 `@SensitiveTool` 的内建工具：

| 工具 | 行为 |
|---|---|
| `base64_encode_text` | 将纯文本按 UTF-8 字节转标准 Base64（RFC 4648、带 `=` 填充、无换行）；`dataUri=true` 时输出 `data:<mimeType>;base64,<内容>` |
| `base64_encode_file` | 读取 `disk`/`path`/`name` 指定的网盘原始文件字节并转标准 Base64/Data URL |
| `base64_save_text_to_file` | 将上述文本编码结果直接写成目标网盘文件，只返回保存元数据，不返回 Base64 正文 |
| `base64_save_file_to_file` | 将网盘原始文件的 Base64/Data URL 编码结果流式写成目标网盘文件，只返回保存元数据，不返回 Base64 正文 |

公共规则：

- 直接转码工具返回结构化 JSON：`content`、`format`（`base64`/`data-uri`）、`mimeType`、`sourceBytes`、`encodedChars`；文件来源另带 `disk`/`path`/`name`。源字节上限默认 8 KiB（`SFC_AI_BASE64_MAX_SOURCE_BYTES`），超限立即拒绝并提示改用存盘或 HTTP 引用。
- `mimeType` 显式可选并校验合法性，不按扩展名猜测：文本缺省 `text/plain;charset=UTF-8`，文件缺省 `application/octet-stream`。
- 存盘工具只做**正向编码存盘**，不解码还原；目标 `targetDisk`/`targetPath`/`targetName` 必填，父目录不存在自动创建。`overwrite` 默认 `false`，已存在同名文件/目录返回 409；来源与目标指向同一文件时即使 `overwrite=true` 也拒绝。
- 存盘不受 8 KiB 直返限制：源字节复用 `SFC_AI_HTTP_UPLOAD_MAX_BYTES`，先流式编码到临时文件再上传 core，成功或失败都在 `finally` 清理临时文件；返回 `saved`、目标位置、`format`、`mimeType`、`sourceBytes`、`outputBytes`、`overwritten`。
- 存盘工具在编码阶段与上传前校验 `SFC_AI_HTTP_UPLOAD_TIMEOUT` 预算；底层 core 上传/下载仍受 `sfc-remote-client`/底层 HTTP 客户端自身超时约束。
- 上述“流式”指 `sfc-ai-service` 侧不会拼出完整 Base64 字符串或完整存盘正文；`SfcCoreFileClient.download` 当前仍可能在 core/Feign 下载链路整体缓冲源文件，这是既有底层限制，本次未修改 `sfc-remote-client`/`sfc-core`。

### 内建 HTTP 抓取工具

`tool/HttpFetchTools` 注册两个不接入离线下载的内建工具，均支持自定义请求方法、请求头和请求体：

| 工具 | 行为 |
|---|---|
| `http_fetch_text` | 发起 HTTP 请求并返回 JSON `{status, finalUrl, contentType, body}`（未跟随的 3xx 另含 `location`）。只适合小文本响应：默认上限 8 KiB，超过上限、非文本 `Content-Type` 或正文含 NUL 字节时报错并提示改用存盘工具 |
| `http_fetch_to_netdisk` | 发起 HTTP 请求并把响应正文保存到网盘。任何状态码只要正文非空都保存（结果带 `status` 与落盘位置），空正文不写盘；默认拒绝覆盖同名文件，`overwrite=true` 才覆盖；目标目录不存在时自动创建 |

公共能力：

- 方法：`GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS`；原始文本 `body`（默认 `text/plain; charset=UTF-8`，不解析引用标记）、JSON 模板 `jsonBody`、multipart 三者互斥。
- `queryParams`：附加到请求 URL 的查询参数；保留 URL 原有查询串并追加、按 URL 规则编码，最终 URL 默认不超过 8 KiB（`SFC_AI_HTTP_QUERY_MAX_URL_BYTES`）。
- `jsonBody`：JSON 模板字符串，先校验模板合法性；未指定 Content-Type 时自动用 `application/json`，显式指定时只允许 `application/json` 或 `application/*+json`。只对 JSON 字符串值中的引用标记展开。
- multipart/form-data：`formFields` 普通文本字段的值可包含引用标记；网盘文件部件由 `uploadDisk`/`uploadPath`/`uploadName` 指定，`uploadEncoding=raw`（默认）上传原始字节，`uploadEncoding=base64` 时把源文件流式编码为 Base64 文本作为文件部件内容（`text/plain; charset=US-ASCII`，默认文件名 `uploadName + ".base64"`，`uploadFileName` 可覆盖）。
- Base64 文件引用标记（无状态，不依赖转码工具、不生成缓存 ID）：
  `{{base64File:{"disk":"public","path":"/docs","name":"a.png"}}}`。
  可用于 `jsonBody` 的 JSON 字符串值、`formFields` 的值、`queryParams` 的值，允许嵌在较长字符串中（如 `data:image/png;base64,{{base64File:...}}`）；字面量 `{{base64File:` 用 `\{{base64File:` 转义（写在 JSON 字符串里时反斜杠按 JSON 规则转义）。不扫描 `headers` 和裸 URL。语法错误、文件不存在、越权、指向目录或超限时整次请求在发送前失败，绝不把标记原样发送。
- 引用展开限额：单次请求所有引用（含 multipart 文件部件与表单/JSON/query 中的引用）累计的源字节总量共用 `SFC_AI_HTTP_UPLOAD_MAX_BYTES`（默认 1 GiB），每次出现都计数；含文件读取/引用的请求使用 `SFC_AI_HTTP_UPLOAD_TIMEOUT` 总超时预算（`http_fetch_to_netdisk` 再加上 `download-timeout`）。JSON 与 multipart 请求体在 AI 服务侧按字面片段加流式 Base64 写出，不构造完整 Base64 字符串；query 必须进入 URL 内存，受最终 URL 8 KiB 上限约束。
- 请求头：任意端到端头（含 `Authorization`、`Cookie`），不会自动携带当前用户凭证，也不维护跨调用 Cookie 会话；`Host`、`Content-Length`、`Connection`、`Transfer-Encoding`、`Accept-Encoding` 等协议控制头由系统管理。
- 安全：仅允许 http/https；默认拒绝私网 / 环回 / 链路本地 / CGNAT 等受限地址，按解析地址绑定 DNS 防重绑定；无请求体时最多跟随 5 跳重定向并逐跳重新校验，跨源剥离 `Authorization` / `Cookie`，带请求体不跟随并返回 `Location`。
- 存盘：先完整下载到本地临时文件，成功后上传 core，失败或超限清理临时文件；`http_fetch_to_netdisk` 与 `http_fetch_text` 均不标 `@SensitiveTool`，不触发确认弹窗。
- 已知底层限制：与 Base64 存盘工具相同，`SfcCoreFileClient.download` 的既有说明指出网盘源文件下载仍可能整体进入内存；本次只保证 AI 服务侧不额外构造完整 Base64 字符串，未跨模块改 `sfc-remote-client`/`sfc-core`。

### 旧数据说明

- **旧 `ai_chat_memory` 表不再使用且不做迁移**：旧实体/Repo/Service 已删除，`ddl-auto=update` 也不会自动删除
  已有旧表；全新库不会创建它。确认不需要后可按 DBA 流程手工 `DROP TABLE ai_chat_memory;`。
- 旧版 SQLite `ai.db` 不参与运行、不迁移；插件期在宿主 MySQL `xyy` 中的 AI 历史数据也不会自动出现。
- 旧 `ai_conversation` 目录行如仍存在，列表可列出但历史 `messages` 为空（新 `AI_SESSION_EVENT` 没有对应事件），
  可按业务需要清理。
- 若需要保留旧对话，只能做一次性离线数据迁移（把旧行按 Spring AI 消息 parts 重建为 `SessionEvent`）；
  当前版本不包含迁移脚本，**不支持**让服务直接指向 SQLite 旧库。

详细机制（事件/轮次/压缩/parts/补偿/历史重建）见
[`docs/learn/chat-context-mechanism.md`](docs/learn/chat-context-mechanism.md)。

---

## 会话记忆架构（Spring AI Session）

### Session / Event / active view / compaction

- 一个对话 = 一个 Spring AI **Session**，`sessionId` 就是前端 `conversationId`（`START_SESSION` 传入/生成的 UUID）；
  首次 `CHAT` 时由 `SessionAdvisors` 懒创建，metadata 写入 `agentName`、`agentModel`，已登录时再写
  `principalName=uid`；**匿名连接不写 `principalName`**（`AI_SESSION_INDEX` 也没有对应行）。
- 消息以 **`SessionEvent` 追加日志**保存（`AI_SESSION_EVENT`）：用户消息、带 reasoning/toolCalls 的 assistant 消息、
  工具结果各占一条 `MESSAGE` 事件；`COMPACTION` 是压缩边界事件（不携带消息）。
- **Turn** = 一条非合成 USER 消息及其后的工具轮次与最终回复。**active view** 是压缩边界投影出的当前上下文
  （最新日志窗口），模型只读 active view；**完整日志只增不删**，历史 REST 读全量日志。
- **Compaction**（`ChatClientService` 中 `SessionAdvisors` 配置）：`TurnCountTrigger(20)` +
  `WindowCompactionStrategy.lastTurns(10)` + `asyncCompaction(true)`。active view 中非合成 USER 轮次**超过 20**
  时，在正常完成后异步裁剪到最近 10 个完整 turn；不拆工具轮次、不生成摘要（无 `CompactionSummarizer`，不额外调 LLM）、
  失败只 warn；STOP/取消不触发压缩。历史接口不受影响（仍读全量非 synthetic MESSAGE 事件）。
- 当前压缩阈值/保留轮数是代码常量，不是环境变量；`LlmModel.contextLength` 暂未参与判断。

### Advisor 链（外 → 内，order 升序）

| order | Advisor | 执行时机 | 职责 |
|---|---|---|---|
| `MIN+200` | `SessionTurnAdvisor`（`SessionAdvisors`） | 每次 ChatClient 调用一次（工具循环外） | `findOrCreate` Session；新 turn 开头为上一轮悬空工具调用补 `UNANSWERED_TOOL_RESULT` 兜底；正常完成后触发 compaction |
| `MIN+300` | `ToolCallingAdvisor`（显式注册，`SfcToolCallingManager`） | 工具循环 | 执行模型请求的工具调用并把结果回给模型；`conversationHistoryEnabled(false)` |
| `MIN+1000` | `SessionMemoryAdvisor`（`SessionAdvisors`） | **每轮模型调用**（循环内） | 读 active view → `PromptHistory` 拼历史 → 保存 user/tool 事件；响应聚合后保存 assistant 事件 |
| `1` | `MessageConvertAdvisor`（自研） | 每轮，位于记忆内层 | 调 `LlmChatAdapter.preprocessMessages`（内置适配器当前透传）；**不得调小 order**，否则会跑到 memory 外层 |
| 最低 | `ChatModel` | 每轮 | 真正请求模型 |

旧的 `SfcChatMemoryAdvisor` / `SfcChatMemory` / `JpaChatMemoryRepository` / `ChatMemoryRepairer` /
`ReasoningAssistantMessage` 等已删除；不会出现新旧两套记忆双写。

### Reasoning、工具调用完整性与 STOP 补偿

- **reasoning 以 Spring AI 原生 `ReasoningPart` 保存**在 assistant 消息的 `parts` 中（`AI_SESSION_EVENT.payload`）；
  `message_content` 只存正文。读回后 `DeepSeekChatModel` / `OpenAiChatModel` 会把它还原为 `reasoning_content`
  回放给模型；历史接口从 `AssistantMessage.getReasoning()` 拼接 `reasoningContent` 给前端。
  纯 reasoning 无正文的 assistant 也会落库（`ChatClientService` 自定义 `messageFilter` 保留）。
- 工具调用轮次中，`SessionMemoryAdvisor` 无条件保存带 toolCalls 的 assistant 与 `ToolResponseMessage`；
  `MessageConvertAdvisor` order=1 保持“位于 memory 内层”的不变量，确保每轮历史注入后再做厂商预处理。
- **STOP / 连接关闭即时中文补偿**：`AgentExecutor` 在 STOP 时按 `dispose() → 取消待审批/进行中的工具（单步异常只 WARN、
  不阻断）→ compensate() → DONE` 顺序收尾；连接关闭路径同样先 `dispose()`，再取消审批/工具，以 `try/finally`
  保证执行补偿，最后 `clearSession()`（无 DONE）。WS 消息发送已做降级（连接关闭/发送失败只 WARN 并丢弃待发消息），
  异常断连不会阻断补偿。`core/session/SessionToolCallCompensator` 读取 active view 最新非 SYSTEM 消息；若为带
  toolCalls 的 assistant，则用 `getEventVersion` + `appendEvents`（CAS）追加一条 `MESSAGE/TOOL` 事件，为每个未完成
  调用写入内容 `"工具调用已被用户中断"` 的 `ToolResponseMessage`（事件 id 为原 assistant 事件 id + `-cancelled`，
  幂等；最多重试 3 次，失败仅 WARN）。
- **框架兜底**：若即时补偿失败/竞态，下一轮 `SessionTurnAdvisor` 会补 `No result was recorded for this tool call.`
  的英文占位结果；两者互斥，不会重复补答。读 prompt 时 `PromptHistory` 还会剔除/忽略孤儿工具消息（不改日志）。
- 未完成的流式 assistant 不会落库（只保存完整聚合响应）；已落库的 assistant(toolCalls) 由上述补偿保留完整性。

### 历史重建与 `AiConversation` 目录

- 服务内 `GET /api/ai/conversation/messages` 从 `SessionService.getEvents(conversationId, EventFilter[eventTypes=MESSAGE,
  excludeSynthetic=true])` 读取**全量原始消息**（不是 active view，排除压缩摘要/边界），映射规则与迁移前一致：
  USER→`user`；ASSISTANT→`ai`（正文 + `reasoningContent`）+ 每个 `ToolCall` 的 `tool(status=pending)`；
  TOOL→按 id 回填 `result=toJson(responseData)`（JSON 字符串，保持旧约定）并置 `status=done`。
  **读取归属**：owner 非空时本人或管理员可读；owner 为空（匿名会话）时匿名请求或管理员可读，其他已登录用户返回
  403 权限不足；匿名读取空历史返回 200。
- `AiConversation` 继续作为**目录/标题/uid/updateAt** 的真相源：`START_SESSION` 时不存在则创建默认“新对话”
  目录（`uid`=当前连接用户，匿名连接为 `null`；`updateAt=now`）；已存在则做 **WS 仅 owner** 校验（owner 非空仅本人；
  owner 为空仅匿名连接；管理员不通过 WS 进入他人会话），无权返回 `ERROR` 且不 ACK。匿名会话可正常 CHAT 公共模型
  （模型的 `uid` 为 `0` 或 `null`）与生成标题，但不会出现在按 uid 查询的列表中。首聊后异步更新标题；每次用户 CHAT
  立即刷新 `updateAt`；列表仍按 `updateAt DESC`。标题生成使用裸 `ChatClient`，不会写入会话日志。
- 标题失败/自动标题关闭不影响目录可见性；重连旧会话不再生成标题。历史接口 `title` 来自目录行。

---

## 协议

### WebSocket 聊天

**经网关端点（前端使用）：** `ws://<网关地址>/api/service/sfc-ai-service/ai/wschat`

**服务内端点（直连/联调）：** `ws://<服务地址>:8091/api/ai/wschat`（网关将 `/api/service/sfc-ai-service/ai/wschat` 重写为此路径）

详细协议定义参见 [docs/websocket-protocol.md](docs/websocket-protocol.md)。

**基本流程：**

```
客户端 ──→ START_SESSION ──→ 服务端
客户端 ←── SESSION_ACK ──── 服务端

客户端 ──→ CHAT {modelId, content} ──→ 服务端
客户端 ←── TEXT "流式片段" ────────── 服务端
客户端 ←── TEXT "更多片段" ────────── 服务端
客户端 ←── DONE ───────────────────── 服务端
```

> 记忆迁移不改变 WS 消息类型/字段。`START_SESSION` 支持匿名连接：新会话创建 `uid=NULL` 的目录并返回
> `SESSION_ACK`，可正常 CHAT 公共模型（模型 `uid` 为 `0` 或 `null`）与生成标题；匿名会话 metadata 无
> `principalName`，不会出现在按 uid 查询的会话列表中。
>
> **WS 入口仅 owner**：已有会话 owner 非空时只允许 uid 相等的本人进入；owner 为空（匿名会话）时只允许匿名连接；
> 管理员不能通过 WS 进入他人会话。无权时返回 `ERROR`（message 形如 `处理消息时发生错误: 权限不足`），
> 不创建、不返回 `SESSION_ACK`。REST 历史读取口径不同（本人或管理员；匿名目录仅匿名或管理员），见上节。

### REST API

以下为**服务内路径**；经网关请在 `/api/service/sfc-ai-service` 后拼接 `ai/...`
（例如 `/api/service/sfc-ai-service/ai/provider`）。

**模型提供商管理：** `/api/ai/provider` — CRUD 管理 OpenAI/DeepSeek 等提供商（API Key、Base URL 等）

**模型管理：** `/api/ai/model` — CRUD 管理可用 AI 模型（关联提供商）

**会话历史：** `GET /api/ai/conversation/list`、`GET /api/ai/conversation/messages?conversationId=`
（字段与迁移前一致；无删除/分页接口）。

**对话附件：** `POST /api/ai/attachment/upload`（仅登录用户，multipart 字段 `file`）、
`GET /api/ai/attachment/content?attachmentId=`（按会话或待发送附件的归属鉴权）。

## 技术栈

| 技术 | 用途 |
|------|------|
| Java 25 + Maven 3.9+ | 开发/构建 |
| Spring Boot 4.0.8（由 `microservices` 聚合器单点声明） | 框架 |
| Spring WebSocket | 实时通信 |
| Spring AI 2.1.1（`spring-ai-openai` / `spring-ai-deepseek`） | AI 模型集成 |
| **Spring AI 2.1.1 Session + `spring-ai-starter-model-session-jdbc`** | 会话记忆：事件日志、active view、compaction、JDBC 仓库 |
| **PostgreSQL**（`postgresql` 驱动） | 独立持久化：`AI_SESSION*` + `ai_conversation` 等业务表 |
| Spring Data JPA（`ddl-auto=update`） | 业务表（会话目录、模型/提供商、审计等） |
| Spring Cloud Alibaba Nacos Discovery / `sfc-local-registry-client` | 服务注册发现（group=`SFC`，namespace=空串；compose 用 Nacos） |
| Project Reactor (Flux) | 流式响应 |
| `sfc-common` / `sfc-common-data` | 仓库内共享库（信封 / 异常 / 工具 / JPA 基座 / `@SfcUID`） |
| `sfc-remote-client` | 回调 core 网盘内部接口（Feign） |

## 项目结构

```
backend
├── pom.xml                                     # Maven 构建（parent = microservices 聚合器）
├── README.md
├── LICENSE                                     # MIT
├── Dockerfile                                  # 数据在外部 PostgreSQL，无 /data 卷
├── docs/
│   ├── websocket-protocol.md                   # WebSocket 消息协议
│   ├── ai-tool-permission-frontend-api.md      # 工具权限相关前端接口
│   ├── frontend-adaptation-checklist.md        # 插件→微服务的前端适配清单
│   └── learn/
│       ├── chat-context-mechanism.md           # Spring AI Session 记忆/上下文/压缩/补偿/表（权威说明）
│       ├── understanding-advisor.md            # Advisor 链与顺序
│       └── how-to-understand-java-spring.md    # Spring AI 项目上手
│
└── src/main
    ├── java/com/sfc/ai/
    │   ├── AiServiceApplication.java           # 微服务启动类（@SpringBootApplication）
    │   ├── AiAutoConfiguration.java            # 装配中枢（显式 @Import 清单；Session 由 starter 自动配置）
    │   ├── annotation/                          # 注解
    │   ├── config/AiWebSocketConfig.java        # WebSocket 端点注册
    │   ├── constant/                            # 消息类型等枚举
    │   ├── controller/                          # REST + WebSocket 处理器 + MetaController
    │   ├── core/                                # 对话执行核心（ChatRunner/AgentExecutor/SessionContext…）
    │   │   ├── adapter/                         # 模型适配器（OpenAI / DeepSeek）
    │   │   ├── advisor/                         # MessageConvertAdvisor 等（旧 SfcChatMemoryAdvisor 已删除）
    │   │   ├── channel/                         # 消息通道（WebSocket / 其它）
    │   │   ├── session/                         # SessionToolCallCompensator（STOP/断连中文补偿）
    │   │   └── tool/                            # 工具调用与审批
    │   ├── identity/                            # 身份设施（X-Sfc-Uid + CurrentUserProvider 实现）
    │   ├── model/                               # po / vo / param / chat 消息与载荷
    │   ├── repo/                                # JPA Repository（SfcBaseRepo；旧 AiChatMemoryRepo 已删除）
    │   ├── service/ + service/impl/             # 业务服务（目录/历史/模型/提供商/审计）
    │   └── tool/                                # 提供给 AI 的工具（网盘、文本搜索等）
    │
    └── resources/
        ├── application.yml                      # 端口 8091 / PostgreSQL / Spring AI Session / Nacos / 内部密钥
        ├── plugin-info.json                     # 旧插件元数据，仍由 MetaController 读取
        ├── config-properties.json               # 同上（管理端模板配置节点）
        └── static/                              # index.umd.js / style.css（/static/** 静态资源）
```

> `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 已随插件自动配置移除；
> `AiAutoConfiguration` 位于启动类同包，由 `@SpringBootApplication` 组件扫描加载，内部仍用显式 `@Import` 清单装配
> Bean。旧的 `core/memory/`、`core/message/` 与 `AiChatMemory*` 已随 Spring AI Session 迁移删除。
> [`microservices/README.md`](../README.md) 与根文档中涉及 AI 数据源的说明已同步为 PostgreSQL。

## 相关文档

- [聊天上下文与会话记忆机制详解（Spring AI Session + PostgreSQL）](docs/learn/chat-context-mechanism.md) — **推荐先读**
- [理解 Spring AI 的 Advisor](docs/learn/understanding-advisor.md)
- [如何理解 Java/Spring Boot 的 LLM 项目设计](docs/learn/how-to-understand-java-spring.md)
- [WebSocket 消息协议](docs/websocket-protocol.md)
- [前端适配清单](docs/frontend-adaptation-checklist.md)
- [工具权限相关前端接口](docs/ai-tool-permission-frontend-api.md)
- 根 compose：[docker-compose-microservice-full.yml](../../docker-compose-microservice-full.yml) 与
  [Docker Compose 快速开始](../../docs/quick-start/docker/docker-compose.md)

## 已知边界

- 没有删除会话接口；Session TTL 默认 60 天写入 `expires_at`，但**当前没有自动清理任务**，读取也不按过期拦截。
- 同一 Session 同一时刻只应有一次进行中的 ChatClient 调用；现有 WS 不阻止同会话并发 CHAT，调用方需避免。
- 压缩按 turn 数（20 触发 / 保留 10），不按 token；`LlmModel.contextLength` 未参与，超大工具结果可能单独超限。
- 旧 `ai_chat_memory` / 旧 SQLite 数据不迁移、不自动删除；`ai_conversation` 旧目录行可能保留为空历史。
- 匿名会话 `uid=null`，不出现在 `/conversation/list`；匿名可凭已知 `conversationId` 经 WS 重连；管理员只能通过 REST
  读取他人历史，WS 不做 admin 放行。
- 多实例部署建议 DBA 预建 Session 表并设 `SFC_AI_SESSION_INITIALIZE_SCHEMA=never`，避免并发 DDL 竞态。

## License

[MIT](LICENSE) © philipxiaoxi

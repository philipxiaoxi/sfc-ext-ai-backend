# 前端适配清单（sfc-ext-ai 插件 → sfc-ai-service 微服务）

> 面向：调用 AI 接口的前端工程。
> 背景：后端 `sfc-ext-ai`（宿主插件）已在 Phase 2 迁为独立微服务 `microservices/sfc-ai-service`。
> 本清单只列**前端需要关注**的变更，并明确区分「不用改」与「必须改」。

---

## 一、不用改的部分（已逐一核对，路径/协议/结构均未变）

| 项目 | 说明 |
|---|---|
| **REST 路径** | 前端经网关的路径保持不变：`/api/service/sfc-ai-service/ai/**`。<br>例如 `/api/service/sfc-ai-service/ai/conversation/*`、`.../ai/adapter/*`、`.../ai/model/*`、`.../ai/provider/*`、`.../ai/query/*`、`.../ai/sensitiveToolCall/*`（服务内控制器路径为 `/api/ai/**`，网关 `RewritePath` 还原） |
| **WebSocket 端点** | 前端经网关保持 `ws://<网关>/api/service/sfc-ai-service/ai/wschat`（服务内端点为 `/api/ai/wschat`；协议见 [`docs/websocket-protocol.md`](websocket-protocol.md)，消息格式未变） |
| **响应信封** | 仍为 `{ code, businessCode, msg, data }`。旧 `JsonResult` 接口与新 `SfcJsonResult` **字段逐字一致**，前端解析逻辑无需改动 |
| **分页结构** | 仍为 `{ content, totalCount, totalPage }`。旧 `CommonPageInfo` 与新 `SfcPageInfo` **字段逐字一致** |
| **鉴权方式** | 仍是会话凭证（`Token` 请求头 / 查询参数 `Token`（WebSocket 用）/ `token` Cookie）。网关校验后注入 `X-Sfc-Uid`；无凭证/无效凭证按匿名（`0` → 服务 uid=`null`）处理 |
| **工具权限接口** | 见 [`docs/ai-tool-permission-frontend-api.md`](ai-tool-permission-frontend-api.md)，未变 |

**结论：前端对 AI 接口的网关 URL、请求体、响应体解析，基本不需要改**（匿名会话与归属口径见第四节）。

---

## 二、必须改的部分

### 1. 调用入口必须走网关（不再直连 core）

AI 接口现在由**独立的 sfc-ai-service**（端口 `8091`）提供，经**网关**（`sfc-gateway`）的服务发现动态路由访问：
`/api/service/{serviceId}/**` 经 `RewritePath` 还原为 `/api/{remaining}`。以本服务为例：

```
前端 REST  /api/service/sfc-ai-service/ai/**        → 网关 → 服务内 /api/ai/**
前端 WS    /api/service/sfc-ai-service/ai/wschat    → 网关 → 服务内 /api/ai/wschat
```

- ✅ 正确：保持前端现有网关路径（`api.ts` / `AiChatService.ts` 使用的 `/api/service/sfc-ai-service/ai/**`、WS `/api/service/sfc-ai-service/ai/wschat`）。
- ❌ 错误：把 AI 请求指向 core 的 `8087` —— core 已不再加载 AI 插件，会 404。
- ❌ 错误：不要把 `/api/ai/**` 当作经网关地址请求，也不要直连 `8091` 绕过网关。`/api/ai/**` 只是服务内路径；网关的 `/api/ai/**` 不匹配本服务的动态路由（会落到 core 兜底路由，core 已无 AI 插件）。
- ⚠️ 若你的前端之前为 AI 单独配置了 baseURL/代理到 core，**请改成经网关的 `/api/service/sfc-ai-service/ai/**`**。

### 2. 绝对不要自己发送 `X-Sfc-Uid`

网关在转发时统一注入信任头 `X-Sfc-Uid`，服务端**直接采信、不做校验**（框架期「信任模式」）。

- 前端**必须**不传这个头；传了等于可以冒充任意用户（越权）。
- 同理不要让浏览器能直连 `8091`：AI 服务只允许内网/本机暴露，对外唯一入口是网关。

### 3. 宿主管理端的「插件配置」AI 面板消失

插件期的 `plugin-info.json` 与 `config-properties.json` **仍保留在** `src/main/resources/`（`static/index.umd.js`、`static/style.css` 也在），并由本服务的 `MetaController`（服务内 `GET /api/meta/pluginInfo`）读取；注册到注册中心的 metadata 也仍声明 `sfc.plugin.info` / `sfc.plugin.autoload`。但 core 已不再加载本插件（插件自动装配机制与 `plugin-lib` 已不存在），因此：

- 管理端里由宿主插件系统渲染的 **AI 配置面板不再存在**（`llm-provider` / `llm-provider-manager` 等节点）。
- 但 AI 服务**自己已提供** LLM 提供商/模型的 REST CRUD，前端配置界面应改为经网关调用它们（服务内路径见括号）：
  - `/api/service/sfc-ai-service/ai/provider/list`、`/get`、`/save`、`/delete`（服务内 `/api/ai/provider/list` 等）
  - `/api/service/sfc-ai-service/ai/model/list`、`/get`、`/save`、`/delete`（服务内 `/api/ai/model/list` 等）

> 这些文件仍在仓库里，不代表本服务重新被宿主当作插件加载；它们是本服务自描述/静态资源的一部分。
> 若前端曾依赖宿主「插件自动注入前端资源」的机制，请改为常规静态资源加载，不要依赖 core 的插件面板。

---

## 三、数据：历史 AI 数据不会自动出现（部署时需人工决策）

- 插件期，AI 的表（会话、消息、提供商、模型、敏感工具调用记录）建在**宿主的 `xyy.db`** 里
  （插件复用宿主的数据源）。
- 现在本服务使用**独立 PostgreSQL 数据库**（compose 中为 `ai-pgsql` 服务的 `postgres` 库；通过
  `SFC_AI_DB_URL` / `SFC_AI_DB_USERNAME` / `SFC_AI_DB_PASSWORD` 配置），与宿主 MySQL `xyy` 完全分离：
  - 对话记忆由 **Spring AI 2.1.1 Session** 持久化到 `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`
    三张表，由应用启动时的 schema 初始化自动创建（`initialize-schema=always`）；不再使用 SQLite `ai.db`。
  - `AiConversation`（会话目录/标题/uid/updateAt）、LLM 提供商/模型、敏感工具调用记录等业务表仍由
    JPA `ddl-auto=update` 维护。
- **旧 `ai_chat_memory` 表不再被读写、不迁移**；旧版 SQLite `ai.db` 中的历史对话也不会自动搬迁。
- 因此**历史 AI 数据不会出现在微服务里**（与此前约定的「数据存储不做迁移，不管已有数据」一致）。
  同样不会自动搬迁的还有旧库中的 LLM 提供商/模型配置与敏感工具调用审计。

**前端可观察到的表现**：对话列表/历史消息为空、LLM 提供商与模型列表为空，需要重新配置。

如果需要保留历史数据，只能由运维/后端在维护窗口做一次性离线迁移（当前版本未提供迁移脚本；
旧 `ai_chat_memory` 与新 `AI_SESSION_EVENT` 的表结构/消息 parts 不互通，不能简单复制表或让服务指向旧库）。

---

## 四、匿名会话与归属口径（迁移后的行为说明）

- **匿名可用**：无有效凭证（网关注入 `X-Sfc-Uid: 0`）按匿名（uid=`null`）处理。匿名 `START_SESSION` 仍会创建
  `ai_conversation` 行（`uid=NULL`、`title="新对话"`、`updateAt=now`）并返回 `SESSION_ACK`；匿名可正常 `CHAT`
  公共模型（模型 `uid` 为 0/null）、首聊生成/更新标题（uid 传 null），匿名读取自己的（或空的）历史返回 200。
  匿名会话 `AI_SESSION.metadata` 无 `principalName`、`AI_SESSION_INDEX` 无对应行，也不会出现在按 uid 查询的
  `/conversation/list` 中（只能凭已知 `conversationId` 重连）。
- **WS `START_SESSION` 仅 owner**：已有会话 owner 非空时只允许 uid 相等的本人进入；owner 为空（匿名会话）时只允许
  匿名连接进入；**管理员不能通过 WS 进入他人会话**。无权时返回 `ERROR`（message 形如
  `处理消息时发生错误: 权限不足`），不创建、不返回 `SESSION_ACK`。
- **REST 历史读取口径不同**：`GET .../conversation/messages` 在 owner 非空时本人或管理员可读；owner 为空
  （匿名会话）时匿名请求或管理员可读，其他已登录用户返回 **403 权限不足**；匿名读空历史返回 **200**。

---

## 五、联调前置清单（缺一项就会看到 404/403/连不上）

| 依赖 | 要求 |
|---|---|
| Nacos | `127.0.0.1:8848` 已启动 |
| 前端调用路径 | REST 经网关 `/api/service/sfc-ai-service/ai/**`；WS 经网关 `/api/service/sfc-ai-service/ai/wschat`；`/api/ai/**` 仅为服务内路径 |
| PostgreSQL（AI 专用） | 数据库可访问；推荐直接用 compose 的 `ai-pgsql`（已等待 healthy 并注入 `SFC_AI_DB_*`，默认 `postgres/test`，生产需覆盖密码）；AI 启动时会自动建 Session 表，账号需有建表权限 |
| `sfc-core` | 已启动并注册；group=`SFC`、namespace=空串 |
| `sfc-ai-service` | 已启动（`8091`）并注册；**同上 group/namespace**，否则「注册成功但互相看不见」 |
| `sfc-gateway` | 已启动；`SFC_JWT_SECRET` 必须注入为 core 的 JWT 会话密钥（core 配置项 `sys.jwt-secret`，两侧同一值且恰好 32 字符），否则 core / 网关**启动即失败** |
| `SFC_INTERNAL_KEY` | **core 与 AI 服务必须配置同一份**：AI 服务调 core 的 `/api/internal/**` 靠它自签凭证；core 侧没配则内部接口一律 403（fail-closed） |
| 浏览器访问 | 只访问网关地址，不要直连 `8087` / `8091` |

> 启动顺序建议：Nacos → core → AI 服务 → 网关。

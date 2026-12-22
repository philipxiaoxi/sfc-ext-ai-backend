# 聊天上下文与会话记忆机制详解（Spring AI Session + PostgreSQL）

> 面向 Node.js/前端开发者的 Spring Boot 解释
>
> **当前实现**：Spring AI 2.1.1 的 Session API + JDBC 仓库，数据存 PostgreSQL。旧版自研 ChatMemory
> （`SfcChatMemoryAdvisor` / `JpaChatMemoryRepository` / `ai_chat_memory` 表）已整体移除：不再读写、
> 不做旧数据迁移、不存在双写。旧文档里提到的 `InMemoryChatMemoryRepository`、`MessageWindowChatMemory(20)`
> 等均已过期，请以本文为准。
>
> **路径口径**：本文直接写的 `/api/ai/...` 是**服务内路径**（直连 `8091`）；浏览器/前端经网关使用
> `/api/service/sfc-ai-service/ai/...`（WS 为 `/api/service/sfc-ai-service/ai/wschat`），网关 `RewritePath`
> 还原为 `/api/ai/...`。详见模块 README 的“WebSocket 与 REST 入口”。

---

## 0. 先理解几个词

| 术语 | 含义 | Node.js 类比 |
|---|---|---|
| **Session** | 一次对话的容器，`id` 就是前端的 `conversationId`（WebSocket `START_SESSION` 里那个 UUID）。本服务没有单独的 sessionId 映射 | `{ id, createdAt, expiresAt, metadata }` |
| **SessionEvent** | 会话日志里的一条**只追加**事件。`EventType.MESSAGE` 携带一条 Spring AI `Message`；`EventType.COMPACTION` 是压缩边界 | 事件日志数组里的一项 |
| **Turn（轮次）** | 一条真实 USER 消息开始，加上它之后的所有工具轮次与最终助手回复，直到下一条 USER 消息之前 | 一个 `user → assistant → ...` 对话回合 |
| **Active view（活动视图）** | 由最新一次 `COMPACTION` 边界投影出的“当前有效上下文”：被 pin 的事件 + 摘要（如有） + 保留的事件。**模型只看 active view** | 过滤日志得到的当前上下文窗口 |
| **Compaction（压缩）** | 轮次太多时追加一条 `COMPACTION` 边界，让旧轮次离开 active view；**日志本身不删不改** | 滑动窗口 + 归档标记 |
| **Synthetic（合成事件）** | 框架为摘要/影子提示词生成的 `synthetic=true` 事件，不是用户或模型真实说过的话 | 带 `synthetic: true` 的派生记录 |

一句话：**日志（`AI_SESSION_EVENT`）是完整事实；active view 是给模型看的窗口；`AiConversation` 是给 UI 看的目录。**

---

## 1. 数据放在哪

本服务使用独立的 **PostgreSQL** 数据库（compose 中为 `ai-pgsql`），与宿主 MySQL `xyy` 分开。
记忆相关一共两类表：

| 表 | 归属 | 作用 |
|---|---|---|
| `AI_SESSION`（PG 中默认小写 `ai_session`） | Spring AI Session JDBC | 会话头：`id`（= conversationId）、`created_at`、`expires_at`、`metadata`（JSON）、`event_version`（乐观锁版本） |
| `AI_SESSION_INDEX` | Spring AI Session JDBC | 会话 metadata 索引。默认索引 `principalName`（本服务在已登录时写入 uid 字符串；**匿名会话不写 `principalName`，因此没有索引行**），也用于按用户查 session |
| `AI_SESSION_EVENT` | Spring AI Session JDBC | **追加式事件日志**：`seq`（自增顺序）、`id`（全局唯一事件 ID）、`session_id`、`timestamp`、`event_type`（`MESSAGE` / `COMPACTION`）、`message_type`（USER/ASSISTANT/TOOL/SYSTEM）、`message_content`（仅正文文本）、`payload`（消息 parts 与 metadata 的 JSON）、`synthetic`、`metadata` |
| `ai_conversation` | 本服务 JPA 实体 `AiConversation` | **会话目录**：`conversationId`、`title`、`uid`、`createAt`、`updateAt`；列表排序与标题展示读它，**不存消息** |

其他 JPA 业务表（LLM 提供商/模型、敏感工具调用记录等）仍在同一个 PostgreSQL 库中，由
`spring.jpa.hibernate.ddl-auto=update` 维护；它们不属于会话记忆，不在本文展开。

### 旧数据怎么处理

- `ai_chat_memory` **不再读写**。对应的 `AiChatMemory` 实体、Repo、Service 已删除；`ddl-auto=update`
  **不会自动删除**已有库里的旧表，全新库也不会再创建它。确认无需保留后可手工 `DROP TABLE ai_chat_memory;`。
- **不做旧数据迁移**：旧 `ai_chat_memory` 里的话不会出现在新会话里；旧版 SQLite `ai.db` 也不会自动搬迁。
- 旧 `ai_conversation` 目录行如果还在原库里：列表仍能列出，但打开后历史消息为空（新会话日志没有对应事件）；
  如不希望保留旧目录，可按业务需要手工清理。
- 新会话的 `AiConversation` 行由 `START_SESSION` 创建（见 §6）。

> 为什么不能直接把旧表复制到新表？`AI_SESSION_EVENT` 的 `payload` 是 Spring AI 的
> `parts` 结构（`text` / `reasoning` / `tool_call` / `tool_result` 等），不是旧的
> `content/reasoningContent/toolCallData` 列；需要迁移时必须按 parts 结构重建事件，不能简单搬列。

### 表结构速览

Spring AI 的 PostgreSQL DDL 位于依赖 jar：
`classpath:org/springframework/ai/session/jdbc/schema-postgresql.sql`，主要列如下：

```sql
AI_SESSION (id PK, created_at, expires_at, metadata TEXT, event_version BIGINT)
AI_SESSION_INDEX (session_id, attr_name, attr_value, PK(session_id, attr_name),
                  FK -> AI_SESSION(id) ON DELETE CASCADE)
AI_SESSION_EVENT (seq IDENTITY, id PK, session_id, "timestamp", event_type,
                  message_type, message_content TEXT, payload TEXT, synthetic BOOLEAN,
                  metadata TEXT, FK -> AI_SESSION(id) ON DELETE CASCADE)
```

- PostgreSQL 未加引号的表名/列名会折叠为小写，所以 SQL 客户端里看到的是 `ai_session`、`ai_session_event` 等。
- `seq` 才是事件顺序依据（`id` 是 UUID 字符串主键）；`"timestamp"` 是 PG 关键字，官方 DDL 中带引号。
- `payload` 以 JSON 保存消息的 `parts`（含 `ReasoningPart`、`ToolCallPart` 等），`message_content`
  只保存可见正文（`TextPart` 拼接）；**reasoning 不在 `message_content` 里**。
- `COMPACTION` 事件不携带消息，只在 `payload` 里记录本次边界的 pinned/summary/preserved/covered 事件 ID。

---

## 2. 启动与 Schema 初始化

`application.yml` 的 `spring.ai.session` 配置（均可用环境变量覆盖）：

| 配置 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| `spring.ai.session.time-to-live` | `SFC_AI_SESSION_TIME_TO_LIVE` | `60d` | 新建 Session 的 TTL（写进 `expires_at`），不随聊天续期；当前没有自动清理任务 |
| `spring.ai.session.allow-system-messages` | — | `false` | 系统提示词每次请求由 `ChatRunner` 拼装，不写入会话日志 |
| `spring.ai.session.repository.jdbc.initialize-schema` | `SFC_AI_SESSION_INITIALIZE_SCHEMA` | `always` | **必须**显式设为 `always`：外部 PostgreSQL 不在 Boot 的“嵌入式库”判定内，默认不会建表 |
| `spring.ai.session.repository.jdbc.continue-on-error` | `SFC_AI_SESSION_CONTINUE_ON_ERROR` | `false` | DDL 失败立即终止启动，避免等到首次对话才报“表不存在” |

启动时的建表分工：

- Spring AI 的 `JdbcSessionRepositorySchemaInitializer` 执行官方 `schema-postgresql.sql`，创建
  `AI_SESSION` / `AI_SESSION_INDEX` / `AI_SESSION_EVENT`（脚本使用 `IF NOT EXISTS`，可重复执行）。
- Hibernate `ddl-auto=update` **只维护本服务的 JPA 业务表**（如 `ai_conversation`），不会创建也不会修改上述三张表。
- 两者共用同一个 `DataSource`；`SessionService`、`JdbcSessionRepository` 由 `spring-ai-starter-model-session-jdbc`
  自动配置提供（`ChatClientService` 只构造注入 `SessionService`）。

> 生产多实例提示：多个实例同时跑 `always` 可能在 PG 系统目录上产生并发 DDL 竞态，且应用账号需要建表权限。
> 若由 DBA 预先执行官方脚本并统一发表，可把 `SFC_AI_SESSION_INITIALIZE_SCHEMA=never` 关掉应用内 DDL；
> 默认的 `always` 面向单实例/开箱即用。

---

## 3. 一次 CHAT 的完整流程

### 3.1 连接与 `START_SESSION`

1. 客户端连网关地址 `ws://<网关>/api/service/sfc-ai-service/ai/wschat`（网关 `RewritePath` 到服务内
   `/api/ai/wschat`）；网关校验凭证并注入 `X-Sfc-Uid`，无有效凭证时注入 `0`，服务按匿名（uid=`null`）处理。
2. 客户端发 `{"type":"START_SESSION","data":{}}`（新会话）或带上历史 `sessionId`（旧会话）。
3. `AgentExecutor.handleStartSession`：
   - 空/空白 `sessionId` → 生成 UUID；**`conversationId == Spring AI Session id`**，不再另建映射。
   - 查 `AiConversation` 目录：不存在则以默认标题“新对话”创建目录行（`uid` 为当前用户，匿名连接为 `null`；
     `updateAt=now`），并标记为“新会话”；已存在则做 **WS 仅 owner** 校验（本人；匿名目录仅匿名连接；管理员
     不通过 WS 进入他人会话；见 §10）。
   - 回 `SESSION_ACK {sessionId}`（匿名新会话同样创建目录行并 ACK）。
   - 注意：**AI_SESSION 本身此时尚未创建**；它由首次 `CHAT` 的 `SessionAdvisors`（`SessionTurnAdvisor` /
     `SessionMemoryAdvisor` 内部的 `findOrCreate`）创建，metadata 由 `ChatClientService` 注入
     （已登录：`principalName`、`agentName`、`agentModel`；匿名：不写 `principalName`，仅 `agentName`、`agentModel`）。
4. 后续 `CHAT {modelId, content}` 校验会话与模型权限后进入 `ChatRunner.run`。

### 3.2 一次带工具调用的 CHAT（日志里发生什么）

以“用户问一句 → 模型先调一个工具 → 再回复”为例：

| 步骤 | 执行者 | 会话日志（`AI_SESSION_EVENT`）追加内容 |
|---|---|---|
| CHAT 到达 | `ChatRunner` | 更新目录 `updateAt=now`；如果是该连接首聊，异步生成标题（见 §6） |
| 第 1 轮前 | `SessionMemoryAdvisor.before` | 读取 active view，拼历史进 prompt；**先追加 `MESSAGE/USER`**（当前用户消息） |
| 第 1 轮模型返回 | `SessionMemoryAdvisor.after` | 聚合完整回复后追加一条 `MESSAGE/ASSISTANT`：`parts` 含 `ReasoningPart`（如有）、`TextPart`（如有）、`ToolCallPart`（每个工具调用） |
| 执行工具 | `ToolCallingAdvisor` → 自定义 `SfcToolCallingManager` → `ToolExecutionManager` | 不直接写日志；工具结果以 `ToolResponseMessage` 通过下一次 memory `before` 写入 |
| 第 2 轮前 | `SessionMemoryAdvisor.before` | 再次读 active view（此时已含 assistant 的 toolCalls）；**追加 `MESSAGE/TOOL`**（工具结果）；因 `conversationHistoryEnabled(false)`，本轮请求只带最新工具结果，历史由 memory 层补齐 |
| 第 2 轮模型返回 | `SessionMemoryAdvisor.after` | 追加最终 `MESSAGE/ASSISTANT`（正文 + reasoning） |
| 整个调用正常结束 | `SessionTurnAdvisor.complete` | 如果 active view 中非合成 USER 轮数 > 20，异步追加 `COMPACTION` 边界（见 §4） |

最终日志里的典型顺序：

```
MESSAGE/USER
MESSAGE/ASSISTANT  (reasoning + toolCalls)
MESSAGE/TOOL       (tool result)
MESSAGE/ASSISTANT  (final text)
```

> 只有**完整聚合后的模型响应**才会写 assistant 事件。流式过程中每个 chunk 会由 `ChatRunner` 直接转成
> `TEXT` 推给前端（含 `reasoningContent`），但不逐 chunk 落库；`SessionMemoryAdvisor` 在响应完成后用
> `ChatClientMessageAggregator` 聚合再保存。

---

## 4. Advisor 链与执行顺序（关键！）

`ChatClientService.getChatClient(...)` 每次构造 `ChatClient` 时注册以下 Advisor；order 升序 = 外 → 内：

| order | Advisor | 执行频率 | 职责 |
|---|---|---|---|
| `HIGHEST_PRECEDENCE + 200` | `SessionTurnAdvisor`（`SessionAdvisors` 提供） | **每次 ChatClient 调用一次**，位于工具循环外 | `findOrCreate` Session；新 turn 开头检查上一轮悬空工具调用并补 `UNANSWERED_TOOL_RESULT` 兜底；正常完成后触发 compaction |
| `HIGHEST_PRECEDENCE + 300` | `ToolCallingAdvisor`（显式注册，工具管理器为 `SfcToolCallingManager`） | 工具循环本体 | 调工具、把 `ToolResponseMessage` 交回下一轮模型；`conversationHistoryEnabled(false)` |
| `HIGHEST_PRECEDENCE + 1000` | `SessionMemoryAdvisor`（`SessionAdvisors` 提供） | **每轮模型调用一次**（循环内） | before：读 active view → `PromptHistory` 拼历史 → 追加当前 user/tool 事件；after：保存聚合后的 assistant 响应 |
| `1` | `MessageConvertAdvisor`（项目自研） | 每轮模型调用 | 调用当前适配器的 `preprocessMessages(...)`（OpenAI / DeepSeek 内置适配器目前为透传，保留扩展点） |
| 最低 | `ChatModel`（`ChatModelCallAdvisor` / `ChatModelStreamAdvisor`） | 每轮 | 真正发 HTTP 请求给模型 |

```java
// ChatClientService 的核心装配（简化）
this.sessionAdvisors = SessionAdvisors.builder(sessionService)
        .compaction(new TurnCountTrigger(20),
                WindowCompactionStrategy.builder().lastTurns(10).build())
        .asyncCompaction(true)
        .memory(memory -> memory.messageFilter(ChatClientService::shouldPersistSessionMessage))
        .build();

List<Advisor> advisors = new ArrayList<>();
advisors.add(toolCallingAdvisor);   // MIN+300
advisors.addAll(sessionAdvisors);   // SessionTurnAdvisor(MIN+200) + SessionMemoryAdvisor(MIN+1000)
advisors.add(new MessageConvertAdvisor(adapter)); // order=1，位于 memory 内层
ChatClient.builder(chatModel).defaultAdvisors(advisors.toArray(Advisor[]::new))...
```

### 为什么要这样排？

- **`SessionTurnAdvisor` 在工具循环外**：它按 turn 工作——查/建会话、补齐上一轮未回答的工具调用、结束时压缩。
  一个 turn 内可能有很多工具轮次，但只应有一个“turn 开始/结束”。
- **`SessionMemoryAdvisor` 在工具循环内**：每轮模型调用都需要“拿最新历史 → 拼 prompt → 存本轮消息”，
  所以工具循环每转一圈它都执行一次。
- **`MessageConvertAdvisor` 必须在 memory 内层**：它的 order=`1` 数值上大于 `SessionMemoryAdvisor.DEFAULT_ORDER`
  （`Integer.MIN_VALUE + 1000`），因此位于 memory 内层。**不要把它调小**，否则首轮历史注入前就执行预处理了。
- **旧的 `SfcChatMemoryAdvisor` 已删除**：不再有“两套记忆”双写；`JpaChatMemoryRepository`、`SfcChatMemory`、
  `ChatMemoryRepairer`、`ReasoningAssistantMessage` 等旧类一并移除。

---

## 5. 上下文如何拼给模型

每次 `SessionMemoryAdvisor.before`：

1. 通过上下文 key `chat_memory_conversation_id`（`SessionAdvisors.session(conversationId)` 写入）拿到 sessionId；
   `findOrCreate` 确保 Session 存在（metadata：已登录时 `principalName=uid`，匿名时无此键；另有
   `agentName=sfc-ai-service`、`agentModel=modelId`）。
2. 读取 **active view**（`EventFilter.active()`）：compaction 后只含被 pin 的事件、摘要（如有）与保留的最近轮次；
   不是全量日志。
3. `PromptHistory` 组装 prompt：
   - 当前请求里的 `SystemMessage` 放最前（系统提示词每次由 `ChatRunner` 构造，不入库）；
   - 接着是 active view 中还原出的历史消息（按日志顺序）；
   - 再放本轮请求消息；与 active view 重叠的部分不会重复。
   - **孤儿工具消息会被过滤**：若某个带 toolCalls 的 assistant 没有全部 tool 结果，`PromptHistory` 会把它与
     残缺结果一起从**本次 prompt** 丢弃（只 warn，不改日志），防止模型 API 报 400。
4. 把本轮请求末尾的 user 消息（第 1 轮）或 tool 结果消息（后续轮）追加入日志。
5. 模型返回后，`after` 把聚合后的响应（每个 `Generation.getOutput()`）追加入日志。

写入过滤（`ChatClientService::shouldPersistSessionMessage`）：默认会跳过空 assistant；但只要 assistant
有正文、有 reasoning、有 toolCalls 或有媒体之一就保存（因此**纯 reasoning 回复也会保留**）。
带 toolCalls 的 assistant 与 `ToolResponseMessage` 由 `SessionMemoryAdvisor` **无条件**保存。

> 工具循环设成 `conversationHistoryEnabled(false)` 是为了让每轮只把“最新一条工具结果”交给
> `ToolCallingAdvisor`，完整历史统一由 `SessionMemoryAdvisor` 注入，避免重复。`PromptHistory` 会按
> 重叠内容与工具调用完整性做去重/清洗。

---

## 6. 压缩（Compaction）

当前配置是 `ChatClientService` 中的代码常量（未做成环境变量）：

```java
.compaction(new TurnCountTrigger(20),
        WindowCompactionStrategy.builder().lastTurns(10).build())
.asyncCompaction(true)
```

含义：

- **触发**：active view 中非合成的 USER 轮次**大于 20**（`TurnCountTrigger` 是严格 `>`）时，在
  `SessionTurnAdvisor.complete` 中触发；`complete` 只在流**正常完成**时执行，STOP/取消不会触发压缩。
- **保留**：`lastTurns(10)` 保留最近 **10 个完整 turn**（turn 边界对齐，不会把工具轮次拆开；最新 turn 永远保留）。
- **不生成摘要**：没有配置 `CompactionSummarizer`，所以被裁掉的旧轮次直接离开 active view，**不额外调用
  LLM、不产生摘要文本**；之后 active view 只含最近 10 轮（以及可能存在的系统/preamble/旧摘要），
  直到再次超过 20 轮触发下一轮压缩。
- **异步执行**：`asyncCompaction(true)` 在响应完成后由 scheduler 执行，不阻塞本轮响应；失败只记 warn，
  下一轮再尝试。
- **日志只增不删**：压缩只是追加一条 `COMPACTION` 事件 + 必要时 synthetic 摘要事件；旧消息事件永久留在
  `AI_SESSION_EVENT` 中（这就是历史接口仍能展示完整对话的原因）。
- **只影响模型上下文，不影响 UI 历史**：历史 REST 读取全量原始消息（见 §8）；被压缩掉的轮次仍会显示。

> 压缩阈值/保留轮数目前写在 `ChatClientService` 中（20 / 10）；要调整需改代码并重新构建。
> `LlmModel.contextLength` 目前不参与压缩决策（压缩是按 turn 数，不是 token 数）。

---

## 7. Reasoning（思维链）、工具调用与消息 parts

Spring AI 2.1.1 的 `Message` 是 **part 序列**：

| part | 用途 |
|---|---|
| `TextPart` | 正文文本（`message.getText()` 只拼它） |
| `ReasoningPart` | 模型推理内容（`AssistantMessage.getReasoning()`） |
| `ToolCallPart` | 工具调用（`AssistantMessage.getToolCalls()`） |
| `ToolResultPart` | 工具结果（`ToolResponseMessage` 的 responses 对应） |

### reasoning 怎么存、怎么回放、怎么展示

1. **流式**：DeepSeek / OpenAI 适配器把推理增量作为 `ReasoningPart`；`ChatRunner` 同时把每个 chunk 的
   reasoning 转成 `TEXT.reasoningContent` 实时推给前端（展示用途）。
2. **聚合与落库**：`SessionMemoryAdvisor.after` 保存聚合后的标准 `AssistantMessage`；
   `SessionEventCodec` 把 `getParts()` 序列化到 `AI_SESSION_EVENT.payload`，`ReasoningPart` 原样保留。
3. **回放**：`SessionEventCodec` 读回仍是带 `ReasoningPart` 的 `AssistantMessage`；`DeepSeekChatModel` /
   `OpenAiChatModel` 在下一轮请求时把 `ReasoningPart` 转回 `reasoning_content`。DeepSeek 工具调用轮次要求
   回传 reasoning，因此这也是工具循环不报错/思考不丢的关键。
4. **历史**：`GET /api/ai/conversation/messages` 把 assistant 的 `getReasoning()` 按文本拼接为
   `reasoningContent`（多段按原顺序 `joining("")`），与历史正文一起返回。

> 不再使用自定义 `ReasoningAssistantMessage` 私有字段：它不在 `parts` 中，Spring AI 2.1.1 的 Session
> codec 不会持久化它，模型回放也读不到。现在 reasoning 是一等公民的 `ReasoningPart`。

### 历史中的工具条目

- assistant 消息带 `ToolCall` 时，历史接口先输出 `role=ai`（有正文或 reasoning 才输出），再为每个工具调用
  输出一条 `role=tool`、`status="pending"` 的条目（`id/name/arguments` 来自 `ToolCall`）。
- 之后的 `ToolResponseMessage` 按 `toolCallId` 回填：`result = toJson(responseData)`（**保持旧约定：
  结果仍是带引号的 JSON 字符串**）、`status="done"`。
- 与迁移前一致的已知表现：后端历史只产生 `pending` / `done`，没有 `errorMessage` 字段；前端历史渲染的
  状态图标兼容性不在本次记忆迁移范围内，保持原契约不变。

---

## 8. 工具调用完整性、STOP 与断连补偿

### 正常工具轮次

- 第 1 轮返回的 assistant 带 `ToolCallPart`，已被 `SessionMemoryAdvisor.after` 写为 `MESSAGE/ASSISTANT`。
- 工具执行后的 `ToolResponseMessage` 由下一轮 `SessionMemoryAdvisor.before` 写为 `MESSAGE/TOOL`。
- 模型 API 要求“带 tool_calls 的 assistant 后面必须紧跟每个 tool_call_id 的 tool 结果”；正常循环满足。

### 中断时的问题

当用户 `STOP` 或 WebSocket 连接关闭时：正在进行的 LLM 流被 `dispose()`，工具被取消（`TOOL_CALL_END
CANCELLED`）。此时：

- **未完成的流式回复不会落库**（没有完整聚合，`SessionMemoryAdvisor.after` 不会执行）；
- 但中断前已完整返回的 `assistant(toolCalls)` 已经写入日志，对应的 `tool` 结果**可能还没写入**
  → 日志尾部出现“带 toolCalls 的 assistant 后无 tool 结果”的悬空序列。

### 本服务的即时中文补偿（`SessionToolCallCompensator`）

`STOP` 时 `AgentExecutor` 的收尾顺序是：`dispose() → 取消待审批/进行中的工具（单步异常只 WARN、不阻断）
→ compensate() → DONE`。其中先调用 `sessionContext.dispose()` 断开响应流订阅，避免工具取消后
`ToolCallingAdvisor` 的下一轮错误结果抢先把“取消异常”写成工具结果；取消待审批与进行中的工具分别用 try/catch
兜底，失败只记 WARN；最后调用 `SessionToolCallCompensator.compensate(conversationId)`。

连接关闭路径同样先 `dispose()`，再取消审批/工具并 `shutdown()`，以 `try/finally` 保证仍会执行补偿，最后
`clearSession()`（不发 DONE）。异常断连时 WebSocket 发送已做降级（连接已关闭/发送失败只 WARN 并丢弃待发消息），
`cancelAll` 的取消通知发送失败也只 WARN，不会阻断会话记忆补偿。

`SessionToolCallCompensator.compensate(conversationId)` 的具体动作：

1. 读 `SessionService.getEventVersion(conversationId)`，再读 **active view** 最新一条非 SYSTEM 消息事件
   （`EventFilter.active().toBuilder().lastN(1).build()`）；如果它不是带 toolCalls 的 assistant，直接返回
   （已有 tool 结果 / 没有悬空）。
2. 为其中每个 `ToolCall` 构造 `ToolResponseMessage.ToolResponse(id, name, "工具调用已被用户中断")`，
   组装成一条 `ToolResponseMessage`，经由 `appendEvents(conversationId, List.of(event), expectedVersion)`
   的 **CAS** 追加为 `MESSAGE/TOOL` 事件（最多重试 3 次）；补偿事件 id 取原 assistant 事件 id + `-cancelled`，
   幂等且不与框架的 `-unanswered` / `-results` 冲突。
3. 读-改-写之间日志被其他写入推进（CAS 失败）或出现异常时，**只记 WARN，不抛出**，不阻断 STOP/DONE。

### 框架的下一轮兜底

即使即时补偿失败（或进程在补偿前崩溃），下一轮 `SessionTurnAdvisor.answerUnansweredCalls` 在 turn 开始时
发现上一轮末尾仍有未回答的 toolCalls，会 CAS 追加一条 `ToolResponseMessage`，每个调用内容为英文
`No result was recorded for this tool call.`。两个机制互补：

- 即时补偿成功 → 最新消息已是 TOOL 结果，下一轮 `SessionTurnAdvisor` 不再补，历史里显示中文占位；
- 即时补偿失败/竞态 → 下一轮由框架英文占位兜底，不会出现两套重复补答；
- 读 prompt 时 `PromptHistory.withoutOrphanToolMessages` 还会再过滤一次孤儿工具消息（不修改日志）。

> 因此历史接口在 STOP 后通常立刻能看到工具条目变为 `done` 且 `result` 为 `"工具调用已被用户中断"`；
> 若即时补偿失败，则该条目暂时保持 `pending`，下一轮聊天后由兜底补齐。

---

## 9. 历史消息如何重建（REST）

`GET /api/ai/conversation/messages?conversationId=...`：

1. `AiConversationController` 按 `conversationId` 查目录（不存在 → 抛“会话不存在”），再由
   `AiConversationController.validateConversationReadAccess` 校验读取权限：
   - owner 非空：沿用 `SfcUIDValidator.validateWithException(uid, true)` → **本人或管理员**可读；
   - owner 为空（匿名会话）：仅**匿名请求（当前 uid=null）或管理员**可读，其他已登录用户返回 **403 权限不足**；
     匿名读取空历史/匿名会话历史返回 200。
2. `AiConversationServiceImpl.getConversationMessages` 读取的是：

   ```java
   sessionService.getEvents(conversationId,
           EventFilter.builder()
                   .eventTypes(Set.of(EventType.MESSAGE))
                   .excludeSynthetic(true)
                   .build());
   ```

   **这是全量原始消息日志**：
   - `activeView` 保持默认 `false` → 压缩覆盖掉的旧轮次仍然返回；
   - `excludeSynthetic(true)` → 不返回 synthetic 摘要/影子消息；
   - 只要 `MESSAGE` → 不返回 `COMPACTION` 边界事件。
   - **不要**改用 `getActiveMessages` / `getMessages(id)` / `EventFilter.active()`：前者会丢被压缩的历史，
     后者会带入 synthetic 摘要与压缩边界，不符合 UI 的“完整历史”语义。

3. 按事件顺序扁平化（与旧 `flattenMessages` 字段语义一一对应）：

   | 事件消息 | 输出 |
   |---|---|
   | `USER` | `role=user, content=message.getText()` |
   | `ASSISTANT` | 有正文或有 reasoning → 追加 `role=ai, content, reasoningContent`（`getReasoning()` 的 part 文本拼接）；然后为每个 `ToolCall` 追加 `role=tool, id, name, arguments, status="pending"` |
   | `TOOL` | 按 `response.id()` 找到 pending 工具条目，回填 `result=toJson(responseData)`、`status="done"` |
   | `SYSTEM` | 忽略（正常不会入库） |

4. 响应仍为 `ConversationHistoryVo { conversationId, title, messages }`，`HistoryMessageVo` 字段与迁移前相同；
   `title` 来自 `AiConversation`。若 `AI_SESSION` 中没有任何事件（例如旧目录尚未产生新会话日志），
   `messages` 为空数组。

---

## 10. `AiConversation`：目录、标题、归属

`AiConversation`（表 `ai_conversation`）**只做目录元数据**，不存消息：

| 字段 | 作用 |
|---|---|
| `conversationId` | 唯一，等于 Spring AI Session id |
| `uid` | 所属用户 ID；列表按它过滤；历史接口 / START_SESSION 按它校验归属；匿名会话为 `null` |
| `title` | 展示标题；新会话由 `START_SESSION` 先写“新对话”，首聊后异步更新 |
| `createAt` / `updateAt` | `updateAt` 用于 `GET /api/ai/conversation/list` 的 `findByUidOrderByUpdateAtDesc` 排序 |

生命周期：

1. **`START_SESSION` 确保目录存在**：不存在则插入 `{conversationId, uid=当前连接用户(匿名连接为 null),
   title="新对话", updateAt=now}`（并发唯一键冲突时回读既有行），匿名连接也会创建并收到 `SESSION_ACK`；
   存在则做归属校验。这样即使标题生成失败/关闭自动标题，会话也可见、可重连，不会等到标题成功后才“凭空出现”。
2. **归属校验（WS 仅 owner）**：目录已有记录时——
   - owner 非空：只允许当前连接 uid 相等的**本人**；管理员不通过 WS 进入他人会话；
   - owner 为空（匿名会话）：只允许**匿名连接**（当前 uid=null）；
   - 其他情况抛出 `SfcJsonException(SYSTEM_FORBIDDEN)`，WS 返回 `ERROR`（`处理消息时发生错误: 权限不足`），
     不创建、不返回 `SESSION_ACK`。

   匿名会话可正常 `CHAT` 公共模型（模型 `uid` 为 `0` 或 `null`）与生成标题（`uid` 传 null，只更新既有目录行），
   但 `uid=NULL` 不会出现在按 uid 查询的会话列表里；`AI_SESSION.metadata` 没有 `principalName`（仍有
   `agentName` / `agentModel`），`AI_SESSION_INDEX` 没有对应 `principalName` 行。`Session` 本身没有 owner
   字段，鉴权发生在入口（`AgentExecutor.validateConversationOwner`，按 `Objects.equals(ownerUid, currentUid)`）。
   注意 **REST 历史读取口径不同**：owner 非空时本人或管理员可读；owner 为空（匿名会话）时匿名请求或管理员可读，
   其他已登录用户返回 403 权限不足（见 §9）。管理员仅可经 REST 读取他人历史，WS 写入不做 admin 放行。
3. **`updateAt`**：每次用户 `CHAT` 一到达即刷新；首聊的标题生成 Future 完成后再刷新一次（标题失败不影响）。
4. **标题**：仅在“目录记录在 `START_SESSION` 时不存在”的新会话的首次 `CHAT` 触发；`ConversationTitleGenerator`
   用裸 `ChatClient`（不带任何 advisor/memory，所以不会写会话日志、不产生历史消息）生成不超过 20 字的标题，
   成功后通过 `updateTitle` 更新**既有**目录行（不新建、不覆盖 uid），再推送 `TITLE_UPDATE`；失败只记日志，
   标题保持“新对话”。匿名新会话同样生成标题（uid 传 null，目录行 uid 仍为 NULL）。重连旧会话不会再触发标题生成。
5. **列表**：`GET /api/ai/conversation/list` 仍按当前 uid 查 `AiConversation`，按 `updateAt DESC`，返回字段不变；
   匿名会话 `uid=NULL` 因此不会出现在任何用户的列表中（只能凭已知 `conversationId` 经 WS 重连）。

> `AiConversation` 与 `AI_SESSION` 不是强外键关系：目录先建、Session 在首聊时按需建；旧目录没有 Session
> 时历史返回空 `messages`。删除会话/自动清理过期 Session 当前仍未提供接口/任务（见 §12）。

---

## 11. 配置与运行参数速查

| 参数 | 默认 | 说明 |
|---|---|---|
| `SFC_AI_DB_URL` | `jdbc:postgresql://localhost:5432/postgres` | **必须**指向 PostgreSQL；compose 中为 `jdbc:postgresql://ai-pgsql:5432/postgres` |
| `SFC_AI_DB_USERNAME` | `postgres` | compose 中与 `ai-pgsql` 的 `POSTGRES_USER` 共用 |
| `SFC_AI_DB_PASSWORD` | `test` | compose 中与 `ai-pgsql` 的 `POSTGRES_PASSWORD` 共用；生产必须覆盖 |
| `SFC_AI_SESSION_TIME_TO_LIVE` | `60d` | Session TTL（仅写入 `expires_at`，不续期） |
| `SFC_AI_SESSION_INITIALIZE_SCHEMA` | `always` | 是否自动建 `AI_SESSION*` 表；生产可由 DBA 预建后改 `never` |
| `SFC_AI_SESSION_CONTINUE_ON_ERROR` | `false` | DDL 失败是否继续启动；默认快速失败 |
| 压缩阈值 / 保留轮数 / 异步 | `20` / `10` / `true` | 当前为 `ChatClientService` 代码常量，非环境变量 |

完整的数据库运行前置、compose、Docker 说明见模块 [README](../../README.md)。

---

## 12. 已知边界（当前实现，不是旧文档里的“内存泄漏”）

- **不再有内存记忆**：之前“连接关闭后内存 Map 不清理”的问题随 `InMemoryChatMemoryRepository` 一起消失；
  现在消息在 PostgreSQL，重启/重连后仍在。
- **没有删除会话的接口**：REST 只有 list / messages；`SessionService.delete` 未被暴露。
- **TTL 不会自动清理**：`time-to-live` 只影响新建 Session 的 `expires_at`；当前没有 `@Scheduled`
  调用 `deleteExpiredSessions`，读取路径也不检查过期。需要清理策略时要单独实现并同步处理目录。
- **没有自动摘要**：压缩策略是无 summarizer 的窗口裁剪；历史文本仍可查，但被裁掉的旧轮次不会进入模型上下文。
  如需摘要/召回，要在 `SessionAdvisors` / compaction 策略上另行扩展。
- **按轮数而不是 token**：当前压缩阈值为 20 个 turn，不读取 `LlmModel.contextLength`；单个超大工具结果/
  超长 reasoning 仍可能让某轮请求超出模型上下文。`TokenCountTrigger` 的估算不计 reasoning，若未来切换需注意。
- **同一会话同一时刻只应有一次进行中的 ChatClient 调用**：框架的 `SessionTurnAdvisor` 假设“一个 session
  一次 call”；当前 WS 仍沿用原有模型，不额外阻止同一会话并发 CHAT。多连接并发写同一会话可能造成消息交错或
  误触发 `UNANSWERED_TOOL_RESULT`，部署/调用方应避免。
- **STOP 后不触发压缩**：`SessionTurnAdvisor.complete` 只会在流正常完成时执行；STOP 中断的 turn 不参与压缩，
  等待后续正常完成的 turn 再触发。即时补偿只负责把悬空工具结果补齐。
- **旧表不自动清理、旧数据不迁移**：`ai_chat_memory` 与旧 `ai_conversation` 仍留在原库（若已存在），
  需要按 §1 的策略人工处理。
- **匿名会话与管理员边界**：匿名（无有效凭证或 `X-Sfc-Uid: 0`）可创建 `uid=NULL` 的会话并正常对话公共模型；
  匿名会话不在按 uid 的会话列表中；WS 入口仅 owner（管理员不能经 WS 进入他人会话），管理员只能经 REST
  历史接口读取他人会话；已登录非 owner 读取匿名会话返回 403。
- **schema 初始化与多实例**：默认 `always` + `continue-on-error=false` 适合单实例；多实例发布建议 DBA
  先执行官方脚本并改 `never`，避免并发 DDL 竞态。
- **`MessageConvertAdvisor` order=1 是不变量**：改动顺序会让厂商预处理看不到已注入的历史 prompt；
  修改 Advisor 链时需保持它在 `SessionMemoryAdvisor` 内层。

---

## 13. Node.js 开发者友好对照表

| Spring Boot / Spring AI 概念 | Node.js 类比 |
|---|---|
| `SessionService` / `JdbcSessionRepository` | 一个持久化到 PostgreSQL 的 session store（不是进程内 `Map`） |
| `Session` + `AI_SESSION_EVENT` | 会话头 + 只追加的事件日志集合 |
| `EventFilter.active()` | 读日志并投影出“当前窗口”（已应用 compaction 边界） |
| `SessionTurnAdvisor` | 每个 turn 外层中间件：确保会话存在、补上一轮悬空工具调用、收尾压缩 |
| `SessionMemoryAdvisor` | 每轮模型调用中间件：读窗口拼历史、把新消息写入事件日志 |
| `ToolCallingAdvisor` + `SfcToolCallingManager` | 工具循环：执行工具并把结果交回模型 |
| `MessageConvertAdvisor` | 模型厂商的请求前预处理钩子（在 memory 内层） |
| `TurnCountTrigger(20)` + `lastTurns(10)` + `asyncCompaction(true)` | 每超过 20 个 turn 就异步把窗口裁到最近 10 个完整 turn，旧日志保留 |
| `ReasoningPart` | 消息结构里的一等公民 reasoning 内容，可持久化与回放 |
| `SessionToolCallCompensator` | STOP/断连时用 CAS 补写中文占位工具结果 |
| `AiConversation` | UI 会话列表/标题/归属/最近更新时间的目录表（不含消息） |
| `ChatClient.prompt().user().stream()` | 类似 `await openai.chat.completions.create({stream: true})` |
| `Flux<ChatResponse>` | Observable / ReadableStream |
| `session.getAttributes()` | 给 `ws` 对象挂自定义属性 |

---

## 14. 源码索引

| 关注点 | 位置（`microservices/sfc-ai-service/src/main/java/com/sfc/ai/`） |
|---|---|
| Advisor 链、compaction、落库过滤 | `core/ChatClientService.java` |
| CHAT 编排、标题 Future、updateAt、流式 TEXT | `core/ChatRunner.java` |
| START_SESSION 归属/目录、STOP/close 补偿调用 | `core/AgentExecutor.java` |
| STOP/断连中文工具补偿（CAS） | `core/session/SessionToolCallCompensator.java` |
| 目录维护、标题更新、历史重建 | `service/impl/AiConversationServiceImpl.java`、`core/ConversationTitleGenerator.java` |
| 历史/列表接口 | `controller/AiConversationController.java` |
| 标题更新/updateAt JPA 查询 | `repo/AiConversationRepo.java` |
| 会话/数据库配置 | `src/main/resources/application.yml` |
| 工具调用生命周期 | `core/tool/SfcToolCallingManager.java`、`core/ToolExecutionManager.java` |
| 厂商 reasoning 展示提取 | `core/adapter/DeepSeekChatAdapter.java`、`core/adapter/OpenAiChatAdapter.java` |
| 旧记忆链路（已删除） | `core/advisor/SfcChatMemoryAdvisor`、`core/memory/*`、`model/po/AiChatMemory`、`repo/AiChatMemoryRepo`、`service/AiChatMemoryService*`、`core/message/ReasoningAssistantMessage` |

Spring AI 框架侧参考源码（本地 Maven 源码 jar 解压，仅用于阅读核对）：
`org.springframework.ai.session.*`（Session / SessionEvent / EventFilter / Compaction）、
`org.springframework.ai.session.advisor.*`（SessionAdvisors / SessionTurnAdvisor / SessionMemoryAdvisor）、
`org.springframework.ai.session.jdbc.*`（JdbcSessionRepository / schema-postgresql.sql）。

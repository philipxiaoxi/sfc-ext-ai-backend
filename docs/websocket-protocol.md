# AI 聊天 WebSocket 消息协议

## 概述

AI 聊天功能通过 WebSocket 连接与后端实时通信。

- **服务内端点（直连/联调）**: `ws://<服务地址>:8091/api/ai/wschat`
- **经网关端点（前端/浏览器）**: `ws://<网关地址>/api/service/sfc-ai-service/ai/wschat`
  （`sfc-gateway` 服务发现动态路由 `/api/service/{serviceId}/**` 经 `RewritePath` 还原为 `/api/ai/wschat`）
- **消息格式**: 纯文本 JSON
- **序列化**: 使用 `com.sfc.common.utils.SfcMapperHolder`（Jackson ObjectMapper）

所有消息使用 UTF-8 编码。

---

## 连接鉴权

前端经网关连接时使用上面的网关端点；`sfc-gateway` 先解析凭证（`Token` 请求头、查询参数 `Token` 或 `token` Cookie；
WebSocket 前端使用查询参数），再注入 `X-Sfc-Uid` 信任头：有效用户注入其 uid，无凭证/凭证无效注入 `0`（匿名）。
本服务只信任网关注入的头，不自行解析 JWT。

服务在握手时由 `SfcUidHandshakeInterceptor` 把 `X-Sfc-Uid` 快照到会话属性；`WebSocketSession.getPrincipal()`
**不是**身份来源。`X-Sfc-Uid` 缺失或为 `0` 均按未登录（uid=`null`）处理：匿名连接仍可握手、`START_SESSION`、
对公共模型 `CHAT` 并生成标题（见“约束规则”#8/#9）。直连服务内端点的内网联调可自行提供 `X-Sfc-Uid`；
生产只允许经网关访问，客户端不要自行伪造该头。

---

## 消息结构

### 请求（客户端 → 服务端）

```json
{
  "type": "<UserMessageType>",
  "data": { ... }
}
```

`data` 字段内容取决于 `type`。

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `UserMessageType` 枚举 | 消息类型 |
| `data` | `Object` | 类型专属数据，按 type 转换为对应 Payload |

对应 Java 类：`com.sfc.ai.model.chat.message.UserRequest`

### 响应（服务端 → 客户端）

```json
{
  "type": "<LlmMessageType>",
  "data": { ... }
}
```

`data` 字段内容取决于 `type`。

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `LlmMessageType` 枚举 | 消息类型 |
| `data` | `Object` | 类型专属数据，按 type 转换为对应 Payload |

对应 Java 类：`com.sfc.ai.model.chat.message.LlmResponse`

---

## 消息类型

### 用户消息类型（`UserMessageType`）

| 枚举值 | 说明 | data Payload |
|--------|------|-------------|
| `START_SESSION` | 开启会话 | `StartSessionPayload` |
| `CHAT` | 发送聊天消息 | `ChatPayload` |
| `REGISTER_TOOL` | 注册动态工具 | `RegisterToolPayload` |
| `TOOL_ACK` | 工具调用确认（响应 TOOL_CALL_REQ） | `ToolCallAckPayload` |
| `APPROVE` | 批准/拒绝敏感工具调用 | `ApprovePayload` |
| `SWITCH_MODE` | 切换授权模式（FULL / NORMAL） | `SwitchModePayload` |
| `STOP` | 停止响应 | 无 |

> **STOP 中断行为**：`STOP` 会中断当前进行中的所有 AI 操作，包括：
> - **LLM 响应流**：立即取消（dispose），后续不再推送 `TEXT` 消息。
> - **异步标题生成**：立即取消，不推送 `TITLE_UPDATE`。
> - **客户端中介工具调用**：取消等待 `TOOL_ACK` 的阻塞，向 LLM 侧抛出异常。
> - **内建服务端工具调用**：对正在执行的虚拟线程发起 `Thread.interrupt()` 硬中断，阻塞 IO 操作（如文件遍历、文件读取）将抛出中断异常并终止。
>
> 被中断的工具会在 `DONE` 之前收到一条或多条 `TOOL_CALL_END` 消息（status 为 `CANCELLED`），客户端可据此区分工具是正常执行、失败还是被用户中断：
>
> - **正常完成**：`TOOL_CALL_END(status=SUCCESS)` → 后续可接 `TEXT` → `DONE "已完成"`
> - **工具失败**：`TOOL_CALL_END(status=ERROR)` → 后续可接 `TEXT` → `DONE "已完成"`
> - **用户中断**：`TOOL_CALL_END(status=CANCELLED)` × N → `DONE "已停止"`
>
> 客户端在收到 `DONE "已停止"` 后，不应再期望收到与本次响应相关的任何消息。如因竞态收到少量残留消息，客户端可忽略 `DONE` 之后到达的残余消息。中断时未完成的流式回复不会保存到对话记忆；会话记忆现已改为 Spring AI Session（`AI_SESSION_EVENT` 事件日志），不再使用旧 `ai_chat_memory`。若中断前 LLM 已发起工具调用，该次调用请求会保留在会话日志中，且服务端会在取消/断连后立即通过 `SessionToolCallCompensator` 为每个未完成的工具调用补写一条内容为“工具调用已被用户中断”的占位工具结果（与旧行为一致）；极端竞态下若即时补偿失败，下一轮开始时会由 `SessionTurnAdvisor` 自动补写英文 `No result was recorded for this tool call.` 兜底，保证后续对话的工具调用序列完整。

### 服务端消息类型（`LlmMessageType`）

| 枚举值 | 说明 | data Payload |
|--------|------|-------------|
| `SESSION_ACK` | 会话确认 | `SessionAckPayload` |
| `TEXT` | 普通文本消息 | `TextPayload` |
| `TITLE_UPDATE` | 对话标题更新 | `TitleUpdatePayload` |
| `THINKING_START` | 模型开始思考 | 待定 |
| `THINKING_END` | 模型思考结束 | 待定 |
| `TOOL_CALL_START` | 工具调用开始 | `ToolCallStartPayload` |
| `TOOL_CALL_END` | 工具调用结束 | `ToolCallEndPayload` |
| `TOOL_CALL` | 工具调用（已废弃，由 TOOL_CALL_START + TOOL_CALL_END 替代） | `ToolCallPayload` |
| `TOOL_CALL_REQ` | 工具调用请求（需要客户端执行并返回结果） | `ToolCallStartPayload` |
| `PERMISSION_REQUEST` | 请求用户批准敏感工具调用 | `PermissionRequestPayload` |
| `MODE_SWITCHED` | 授权模式切换确认 | `TextPayload` |
| `REGISTER_TOOL_ACK` | 工具注册确认 | `String`（工具名称） |
| `DONE` | 响应结束 | `DonePayload` |
| `ERROR` | 错误消息 | `ErrorPayload` |

---

## Payload 类型

### ChatPayload

用于 `CHAT` 消息。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `modelId` | `Long` | 是 | 模型 ID（对应 `LlmModel.id`） |
| `content` | `String` | 有附件时可为空 | 聊天消息内容；仅有图片时可为空字符串 |
| `attachments` | `MediaAttachmentRef[]` | 否 | 本轮显式附图引用；纯文本消息可省略。每轮显式附图与 AI 读图合计最多 4 张、单图 ≤10 MiB、合计 ≤20 MiB |

```json
{
  "type": "CHAT",
  "data": {
    "modelId": 1,
    "content": "看看这张图",
    "attachments": [
      {
        "modality": "image",
        "source": "netdisk",
        "disk": "private",
        "path": "/相册",
        "name": "cat.png"
      },
      {
        "modality": "image",
        "source": "attachment",
        "attachmentId": "已上传返回的附件ID"
      }
    ]
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ChatPayload`

### StartSessionPayload

用于 `START_SESSION` 消息。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `sessionId` | `String` | 否 | 可选的会话 ID，不传则由服务端生成 UUID |

```json
{
  "type": "START_SESSION",
  "data": {
    "sessionId": "550e8400-e29b-41d4-a716-446655440000"
  }
}
```

```json
{
  "type": "START_SESSION",
  "data": {}
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.StartSessionPayload`

### SessionAckPayload

用于 `SESSION_ACK` 消息。

| 字段 | 类型 | 说明 |
|------|------|------|
| `sessionId` | `String` | 服务端确认的会话 ID |

```json
{
  "type": "SESSION_ACK",
  "data": {
    "sessionId": "550e8400-e29b-41d4-a716-446655440000"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.SessionAckPayload`

### TextPayload

用于 `TEXT` 消息，以及 `MODE_SWITCHED` 消息（授权模式切换确认，此时仅 `content` 字段有值）。

| 字段 | 类型 | 说明 |
|------|------|------|
| `content` | `String` | 文本回复内容（`TEXT` 为 LLM 回复；`MODE_SWITCHED` 为切换提示，如 `"授权模式已切换为: 完全授权"`） |
| `reasoningContent` | `String` | 思维链内容（仅 `TEXT` 消息使用，`MODE_SWITCHED` 不携带） |

```json
{
  "type": "TEXT",
  "data": {
    "content": "你好，我是xxx模型，有什么能帮助我吗？"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.TextPayload`

### ErrorPayload

用于 `ERROR` 消息。

| 字段 | 类型 | 说明 |
|------|------|------|
| `message` | `String` | 错误描述 |

```json
{
  "type": "ERROR",
  "data": {
    "message": "模型不存在"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ErrorPayload`

### DonePayload

用于 `DONE` 消息。

| 字段 | 类型       | 说明 |
|------|----------|------|
| `reason` | `String` | 停止原因 |
| `modelId` | `String` | 模型 ID（数据库主键） |
| `time` | `Long`   | 调用耗时（毫秒） |

```json
{
  "type": "DONE",
  "data": {
    "reason": "已完成",
    "modelId": "deepseek-v4-flash",
    "time": 3521
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.DonePayload`

### TitleUpdatePayload

用于 `TITLE_UPDATE` 消息，在首次 CHAT 后异步推送对话标题。

| 字段 | 类型 | 说明 |
|------|------|------|
| `title` | `String` | 生成的对话标题（≤20 字） |
| `conversationId` | `String` | 对应的会话 ID |

```json
{
  "type": "TITLE_UPDATE",
  "data": {
    "title": "文件查找方法",
    "conversationId": "550e8400-e29b-41d4-a716-446655440000"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.TitleUpdatePayload`

### RegisterToolPayload

用于 `REGISTER_TOOL` 消息，客户端注册一个动态工具的定义。注册成功后服务端返回 `REGISTER_TOOL_ACK`（data 为工具名称字符串）。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | `String` | 是 | 工具名称（在当前会话中唯一） |
| `description` | `String` | 是 | 工具描述，供 LLM 理解工具用途 |
| `parameters` | `String` | 是 | JSON Schema 字符串，定义工具参数 |
| `sensitive` | `boolean` | 否 | 是否为敏感操作，默认 false。设为 true 时需同时提供 `purposeTemplate` |
| `purposeTemplate` | `String` | 否 | 用途说明模板，支持 `{paramName}` 占位符。例如 `"删除文件 {path}/{name}"` |

```json
{
  "type": "REGISTER_TOOL",
  "data": {
    "name": "my_custom_tool",
    "description": "自定义工具，用于执行 xxx 操作",
    "parameters": "{\"type\":\"object\",\"properties\":{\"input\":{\"type\":\"string\"}},\"required\":[\"input\"]}"
  }
}
```

注册敏感工具示例：
```json
{
  "type": "REGISTER_TOOL",
  "data": {
    "name": "delete_remote_file",
    "description": "删除远程服务器上的文件",
    "parameters": "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"}},\"required\":[\"path\",\"name\"]}",
    "sensitive": true,
    "purposeTemplate": "删除远程文件 {path}/{name}"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.RegisterToolPayload`

### PermissionRequestPayload

用于 `PERMISSION_REQUEST` 消息，当 AI 调用敏感工具且用户处于普通授权模式时，服务端向客户端请求用户批准。

| 字段 | 类型 | 说明 |
|------|------|------|
| `toolCallId` | `String` | 工具调用 ID，用于客户端后续发送 `APPROVE` 时关联 |
| `toolName` | `String` | 工具名称 |
| `purpose` | `String` | 运行时生成的用途说明（含具体参数值），例如 `"删除文件 private:/doc/report.pdf"` |
| `arguments` | `Object` | 工具调用参数 |

```json
{
  "type": "PERMISSION_REQUEST",
  "data": {
    "toolCallId": "call_001",
    "toolName": "delete",
    "purpose": "删除文件 private:/doc/report.pdf",
    "arguments": {
      "disk": "private",
      "path": "/doc",
      "name": "report.pdf"
    }
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.PermissionRequestPayload`

### ApprovePayload

用于 `APPROVE` 消息，客户端对 `PERMISSION_REQUEST` 的响应，表示批准或拒绝本次工具调用。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `toolCallId` | `String` | 是 | 工具调用 ID，与对应 `PERMISSION_REQUEST` 的 `toolCallId` 一致 |
| `approved` | `boolean` | 是 | `true` 批准执行，`false` 拒绝 |

```json
{
  "type": "APPROVE",
  "data": {
    "toolCallId": "call_001",
    "approved": true
  }
}
```

```json
{
  "type": "APPROVE",
  "data": {
    "toolCallId": "call_001",
    "approved": false
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ApprovePayload`

### SwitchModePayload

用于 `SWITCH_MODE` 消息，客户端切换当前 AI 会话的授权模式。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `mode` | `String` | 是 | `"FULL"` 完全授权（敏感工具直接执行），`"NORMAL"` 普通授权（敏感工具需确认） |

```json
{
  "type": "SWITCH_MODE",
  "data": {
    "mode": "FULL"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.SwitchModePayload`

### ToolCallAckPayload

用于 `TOOL_ACK` 消息，客户端响应 `TOOL_CALL_REQ`，返回工具执行结果。

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `id` | `String` | 是 | 工具调用 ID，与对应 TOOL_CALL_REQ 的 id 一致 |
| `name` | `String` | 是 | 工具函数名称 |
| `arguments` | `Object` | 是 | 调用参数（与 TOOL_CALL_REQ 中的参数一致） |
| `result` | `String` | 是 | 工具执行结果 |

```json
{
  "type": "TOOL_ACK",
  "data": {
    "id": "call_abc123",
    "name": "my_custom_tool",
    "arguments": {"input": "test"},
    "result": "执行成功"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ToolCallAckPayload`

### ToolCallStartPayload

用于 `TOOL_CALL_START` 消息，表示 LLM 发起了一次工具调用。也用于 `TOOL_CALL_REQ` 消息，表示服务端请求客户端执行工具。

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `String` | 工具调用唯一 id，用于关联 TOOL_CALL_START 与 TOOL_CALL_END |
| `name` | `String` | 工具名称 |
| `arguments` | `String` | 工具参数（JSON 格式字符串） |

```json
{
  "type": "TOOL_CALL_START",
  "data": {
    "id": "call_abc123",
    "name": "search_files",
    "arguments": "{\"query\": \"test\"}"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ToolCallStartPayload`

### ToolCallEndPayload

用于 `TOOL_CALL_END` 消息，表示 LLM 发起的工具调用已执行完成。

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | `String` | 工具调用唯一 id，与 TOOL_CALL_START 的 id 对应 |
| `name` | `String` | 工具名称 |
| `result` | `String` | 工具执行结果（`SUCCESS` 时有值） |
| `status` | `String` | 工具调用执行状态：`SUCCESS`（成功） / `ERROR`（异常失败） / `CANCELLED`（被用户中断） |
| `errorMessage` | `String` | 错误信息（`ERROR` 或 `CANCELLED` 时有值） |
| `attachments` | `MediaAttachmentVo[]` | 可选；`read_netdisk_image` 成功读取并加入会话上下文的图片元数据 |

```json
{
  "type": "TOOL_CALL_END",
  "data": {
    "id": "call_abc123",
    "name": "search_files",
    "result": "[\"file1.txt\", \"file2.txt\"]",
    "status": "SUCCESS"
  }
}
```

```json
{
  "type": "TOOL_CALL_END",
  "data": {
    "id": "call_abc123",
    "name": "search_files",
    "status": "ERROR",
    "errorMessage": "文件不存在"
  }
}
```

```json
{
  "type": "TOOL_CALL_END",
  "data": {
    "id": "call_abc123",
    "name": "search_files",
    "status": "CANCELLED",
    "errorMessage": "用户中断了工具调用"
  }
}
```

对应 Java 类：`com.sfc.ai.model.chat.payload.ToolCallEndPayload`

---

## 协议流程

### 消息处理时序

```
客户端                             服务端
  |                                  |
  |--- START_SESSION --------------->|  第一条消息必须为 START_SESSION
  |<--- SESSION_ACK ----------------|  返回本次确认的会话 ID
  |                                  |
   |--- REGISTER_TOOL --------------->|  （可选）注册动态工具定义
   |<--- REGISTER_TOOL_ACK ----------|  工具注册确认（data 为工具名称字符串）
  |                                  |
  |--- CHAT ------------------------>|  后续消息需先通过 START_SESSION
  |                                  |  （首次 CHAT 时异步生成标题）
  |<--- TITLE_UPDATE ---------------|  推送对话标题（首次对话时） data: {title, conversationId}
  |<--- TOOL_CALL_START ------------|  LLM 决定调用内建工具（id: call_xxx）
  |                                  |  服务端执行工具调用
  |<--- TOOL_CALL_END --------------|  内建工具执行完成（id: call_xxx）
  |<--- TOOL_CALL_REQ --------------|  LLM 调用动态注册工具，请求客户端执行（id: req_xxx）
  |--- TOOL_ACK -------------------->|  客户端返回工具执行结果（id: req_xxx）
  |<--- TEXT "回复内容" -------------|  LLM 最终回复
   |                                  |
   |--- STOP ------------------------>|  中断当前响应（LLM 流/工具调用/标题生成）
   |<--- TOOL_CALL_END --------------|  被中断的工具（id: call_xxx, status: CANCELLED）
   |<--- DONE "已停止" --------------|
  |                                  |
  |--- CHAT ------------------------>|  可继续发送新消息
  |<--- TEXT "回复内容" -------------|
  |                                  |
    （WebSocket 连接关闭）
```

### 敏感工具审批流程

当 LLM 调用被标记为敏感的工具（如删除文件）且当前会话处于普通授权模式时：

```
客户端                             服务端
  |                                  |
  |--- CHAT ------------------------>|  用户发送消息
  |                                  |  LLM 决定调用敏感工具（如 delete）
  |<--- TOOL_CALL_START -------------|  LLM 发起工具调用
  |<--- PERMISSION_REQUEST ----------|  请求用户批准：{toolCallId, toolName, purpose, arguments}
  |--- APPROVE --------------------->|  用户批准：{toolCallId, approved: true}
  |                                  |  服务端执行工具
  |<--- TOOL_CALL_END ---------------|  工具执行结果（status: SUCCESS/ERROR）
  |<--- TEXT "已删除 xxxx" ----------|  LLM 后续回复
  |<--- DONE "已完成" ---------------|
```

用户拒绝时：
```
  |<--- PERMISSION_REQUEST ----------|  请求用户批准
  |--- APPROVE --------------------->|  用户拒绝：{toolCallId, approved: false}
  |<--- TOOL_CALL_END ---------------|  status: CANCELLED, errorMessage: "用户拒绝了操作"
  |<--- TEXT "已取消删除操作" -------|  LLM 后续回复
  |<--- DONE "已完成" ---------------|
```

完全授权模式下敏感工具直接执行，不会发送 `PERMISSION_REQUEST`：

```
  |--- SWITCH_MODE ------------------>|  {mode: "FULL"}
  |<--- MODE_SWITCHED "授权模式已切换为: 完全授权"
  |--- CHAT ------------------------>|
  |<--- TOOL_CALL_START -------------|  LLM 调用敏感工具
  |<--- TOOL_CALL_END ---------------|  直接执行，无需用户批准
```

切换回普通授权：
```
  |--- SWITCH_MODE ------------------>|  {mode: "NORMAL"}
  |<--- MODE_SWITCHED "授权模式已切换为: 普通授权"
```

> **注意**：授权模式仅对当前 WebSocket 连接生效，连接断开后重新建立时默认为普通授权模式。

### 约束规则

1. **START_SESSION**：每条 WebSocket 连接的第一条消息必须为 `START_SESSION` 类型，且整个连接生命周期内仅允许发送一次。
2. **会话 ID**：`START_SESSION` 的 `data` 中可传入 `sessionId` 字符串指定会话 ID，不传则由服务端生成 UUID。服务端通过 `SESSION_ACK` 消息返回最终确定的会话 ID。
3. **消息顺序**：`START_SESSION` 完成前拒绝所有其他消息类型。
4. **模型权限**：`CHAT` 消息中指定的模型，其 `uid` 必须为 0/null（公共模型）或等于当前用户 ID，否则返回 `ERROR`；匿名连接只能使用公共模型。
5. **会话目录与标题生成**：`START_SESSION` 时若 `conversationId` 尚无会话目录（`ai_conversation`）记录，服务端会先创建默认标题“新对话”的目录记录；这类新会话（包括匿名连接创建、`uid=NULL` 的目录）在首次 `CHAT` 时会异步生成标题并更新该目录记录，成功后通过 `TITLE_UPDATE` 消息推送。标题生成失败/被停止不影响正常对话与目录可见性（保持“新对话”）。重连已存在的会话不再生成标题。
6. **工具注册**：`REGISTER_TOOL` 应在 `CHAT` 之前发送，`CHAT` 发送后注册的工具不会影响当前正在进行的 LLM 调用，但会影响下一次 `CHAT` 创建的 ChatClient。注册成功后服务端返回 `REGISTER_TOOL_ACK` 消息，`data` 为工具名称字符串。
7. **TOOL_CALL_REQ / TOOL_ACK**：当 LLM 调用动态注册的工具时，服务端会发送 `TOOL_CALL_REQ` 并阻塞等待客户端返回 `TOOL_ACK`。客户端应在接收到 `TOOL_CALL_REQ` 后尽快执行对应操作并回复 `TOOL_ACK`，否则将阻塞 LLM 响应（超时 60 秒后抛出异常）。
8. **会话归属（WS 仅 owner）**：`START_SESSION` 对已存在的会话目录校验归属——owner 非空时只允许当前连接 uid 相等的**本人**；owner 为空（匿名会话）时只允许**匿名连接**；**管理员不能通过 WS 进入他人会话**。无权时返回 `ERROR`（message 形如 `处理消息时发生错误: 权限不足`），不创建、不返回 `SESSION_ACK`。REST 历史接口（服务内 `/api/ai/conversation/messages`）口径不同：owner 非空时本人或管理员可读；owner 为空时匿名请求或管理员可读，其他已登录用户返回 403 权限不足。
9. **匿名会话**：无有效凭证（网关注入 `X-Sfc-Uid: 0`，或直连时缺省该头）按匿名（uid=`null`）处理。匿名 `START_SESSION` 仍会创建 `ai_conversation` 行（`uid=NULL`、`title="新对话"`、`updateAt=now`）并返回 `SESSION_ACK`；匿名可正常 `CHAT` 公共模型（模型 `uid` 为 0/null）并生成/更新标题（uid 传 null）；匿名读取（空）历史返回 200。匿名会话的 `AI_SESSION.metadata` 无 `principalName`、`AI_SESSION_INDEX` 无对应行，也不出现在按 uid 查询的会话列表中（只能凭已知 `conversationId` 重连）。

### 错误码

所有错误响应使用 `LlmMessageType.ERROR`，数据在 `data.message` 字段中：

```json
{
  "type": "ERROR",
  "data": {
    "message": "错误描述"
  }
}
```

常见错误：

| 场景 | 响应 message |
|------|-------------|
| JSON 解析失败 | `消息格式错误，无法解析` |
| 消息类型为空 | `消息类型不能为空` |
| 重复 START_SESSION | `START_SESSION 仅允许发送一次` |
| 未发送 START_SESSION | `请先发送 START_SESSION 消息开启会话` |
| CHAT 缺少参数 | `CHAT 消息缺少 modelId 或 content` |
| 模型不存在 | `模型不存在` |
| 无权访问模型 | `无权访问该模型` |
| START_SESSION 进入无权访问的已有会话 | `处理消息时发生错误: 权限不足` |
| 未知消息类型 | `未知消息类型: xxx` |
| APPROVE 时找不到对应待批准的工具 | `未找到待批准的工具调用: xxx` |

---

## 完整示例

### 正常对话

```
→ {"type":"START_SESSION","data":{}}
← {"type":"SESSION_ACK","data":{"sessionId":"550e8400-e29b-41d4-a716-446655440000"}}

→ {"type":"CHAT","data":{"modelId":1,"content":"你好"}}
← {"type":"TITLE_UPDATE","data":{"title":"文件查找方法","conversationId":"550e8400-e29b-41d4-a716-446655440000"}}
← {"type":"TOOL_CALL_START","data":{"id":"call_001","name":"search_files","arguments":"{\"query\":\"test\"}"}}
← {"type":"TOOL_CALL_END","data":{"id":"call_001","name":"search_files","result":"[\"a.txt\"]","status":"SUCCESS"}}
← {"type":"TEXT","data":{"content":"文件查找中..."}}
← {"type":"DONE","data":{"reason":"已完成"}}

→ {"type":"CHAT","data":{"modelId":1,"content":"帮我搜索"}}
← {"type":"TOOL_CALL_START","data":{"id":"call_002","name":"search_files","arguments":"{\"query\":\"配置文件\"}"}}
← {"type":"TOOL_CALL_END","data":{"id":"call_002","name":"search_files","status":"ERROR","errorMessage":"目录不存在"}}
← {"type":"TEXT","data":{"content":"搜索时遇到错误"}}

→ {"type":"STOP","data":null}
← {"type":"TOOL_CALL_END","data":{"id":"call_003","name":"read_file","status":"CANCELLED","errorMessage":"用户中断了工具调用"}}
← {"type":"DONE","data":{"reason":"已停止"}}
```

### 异常场景

```
→ {"type":"CHAT","data":{"modelId":1,"content":"你好"}}
← {"type":"ERROR","data":{"message":"请先发送 START_SESSION 消息开启会话"}}

→ {"type":"START_SESSION","data":{}}
← {"type":"SESSION_ACK","data":{"sessionId":"550e8400-e29b-41d4-a716-446655440000"}}

→ {"type":"START_SESSION","data":{}}
← {"type":"ERROR","data":{"message":"START_SESSION 仅允许发送一次"}}
```

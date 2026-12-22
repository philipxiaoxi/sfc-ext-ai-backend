# 理解 Spring AI 的 Advisor

> 为什么 Java 设计感觉比 Python/Node.js 复杂？

---

## Advisor 是什么

**Advisor = 中间件。** 在 LLM 调用的前后自动插入逻辑。

### Node.js 类比

```js
// Express 中间件
app.use(loadHistory);   // before: 调用前加载历史
app.use(saveHistory);   // after:  调用后保存历史
app.post('/chat', handler);
```

```java
// Spring AI Advisor
ChatClient.builder(chatModel)
    .defaultAdvisors(
        // 2.1.1 的 Session 记忆由 SessionAdvisors 提供：
        // SessionTurnAdvisor（整个 turn 外层）+ SessionMemoryAdvisor（每轮模型调用）
        SessionAdvisors.builder(sessionService)
            .compaction(new TurnCountTrigger(20),
                    WindowCompactionStrategy.builder().lastTurns(10).build())
            .asyncCompaction(true)
            .build()
    )
    .build();
```

本项目不再使用旧版的 `MessageChatMemoryAdvisor` / `SfcChatMemoryAdvisor`：对话消息以 **Spring AI 2.1.1 Session 事件日志**（`AI_SESSION_EVENT`）为准，由 `SessionMemoryAdvisor` 读写。完整机制见 [`chat-context-mechanism.md`](chat-context-mechanism.md)。

---

## 为什么感觉比 Python/Node.js 复杂

**Python/Node.js 是露出的，Java 是包住的。**

```python
# Python: 一眼看到所有细节
memory.chat_memory.add_user_message("你好")
memory.chat_memory.add_ai_message(reply)
```

```java
// Java: 只看到 builder，里面干了什么？不知道
ChatClient.builder(chatModel)
    .defaultAdvisors(sessionAdvisors)
    .build();

chatClient.prompt().user("你好").stream();
// ^ 谁帮你存消息了？Advisor。Advisor 怎么存的？需要看源码。
```

**Python/Node.js 允许渐进式理解：** 先调 `chat()` 跑通，再慢慢加 memory、加 tool。每一步都在增加认知，不是一次性全盘接受。

**Java 的 builder + 自动装配 + 中间件 三重抽象叠在一起，不看源码不知道默默帮你做了什么。**

---

## 但这不是"Java 不行"，是框架定位不同

| 维度 | Python/Node.js | Java/Spring Boot |
|---|---|---|
| 设计哲学 | 透明可控 | 自动化工程 |
| 上手路径 | 从简到繁渐近 | 搭好框架再运行 |
| 理解成本 | 写在明面上 | 需猜背后逻辑 |
| 适用场景 | 原型、快速迭代 | 长期维护的企业项目 |

Spring AI 的 `Advisor` 是典型——它替你干了"加载历史→发请求→存历史"三件事。你不用写，但**不看源码就不知道它干了这三件事**。

---

## 本项目的 Advisor 链：4 层，各有分工

`Ordered.HIGHEST_PRECEDENCE` 就是 `Integer.MIN_VALUE`；**order 越小越靠外**，请求先经过外层、响应最后回到外层。

| 顺序（外 → 内） | Advisor | order | 执行时机 | 负责什么 |
|---|---|---|---|---|
| 1 | `SessionTurnAdvisor`（`SessionAdvisors.build()` 提供） | `MIN + 200` | 整个 `ChatClient` 调用一次（工具循环之外） | 找到/创建 Session；新 turn 开始时检查上一轮是否有未回答的工具调用（有则补 `UNANSWERED_TOOL_RESULT` 占位结果）；正常完成后按 `TurnCountTrigger(20)` 触发压缩 |
| 2 | `ToolCallingAdvisor`（显式注册，使用自定义 `SfcToolCallingManager`） | `MIN + 300` | 工具循环本体 | 执行模型请求的工具调用、把工具结果交回下一轮模型；`conversationHistoryEnabled(false)` |
| 3 | `SessionMemoryAdvisor`（`SessionAdvisors.build()` 提供） | `MIN + 1000` | **每轮模型调用**（工具循环内） | before：读 active view，交给 `PromptHistory` 拼历史并把本轮 user / tool 消息追加为 MESSAGE 事件；after：把聚合后的 assistant 响应（含 `ReasoningPart` / `ToolCallPart`）追加为 MESSAGE 事件 |
| 4 | `MessageConvertAdvisor`（项目自研，order 保持 `1`） | `1` | 每轮模型调用，位于 memory 内层 | 调用所选 `LlmChatAdapter.preprocessMessages(...)` 做厂商侧消息转换（内置 OpenAI / DeepSeek 适配器当前为透传） |
| 5 | `ChatModel`（`ChatModelCallAdvisor` / `ChatModelStreamAdvisor`） | 最低 | 每轮模型调用 | 真正发 HTTP 请求给模型 |

> ⚠️ `MessageConvertAdvisor` 的 order `1` **必须大于** `SessionMemoryAdvisor.DEFAULT_ORDER`（`MIN + 1000`，即 `-2147482648`）。数值上 `1` 更大，所以它在 memory 内层，能看到已经注入历史的完整 prompt。**不要把它改小**（例如 `HIGHEST_PRECEDENCE + 500`），否则它会跑到 memory 外层，第一轮在历史注入之前就执行了预处理。

### 为什么 Session 有两个 Advisor？

- **`SessionTurnAdvisor` 管“一个 turn”**：一个 turn = 一条 user 消息 + 随后的所有工具轮次 + 最终回复。所以它放在工具循环外，整个调用只执行一次；查会话、补齐上一轮悬空工具结果、判断是否压缩都在这里。
- **`SessionMemoryAdvisor` 管“一轮模型调用”**：工具循环每转一圈都会重新调用模型，每轮都需要把最新历史拼进 prompt，并把这一轮产生的消息落库。所以它在工具循环内，每轮执行一次。

两者由 `SessionAdvisors.builder(sessionService).compaction(...).asyncCompaction(true).build()` 一起构建；**不要再同时注册旧的 `SfcChatMemoryAdvisor`**，否则会出现两套记忆双读双写。

### 工具调用时，一轮 CHAT 里 Advisor 怎么走？

```
ChatClient.call/stream（一次 CHAT）
└─ SessionTurnAdvisor              ← 整个 turn 只进一次；结束时触发 compaction
   └─ ToolCallingAdvisor            ← 工具循环：模型要调工具就执行、再回模型
      ├─ SessionMemoryAdvisor       ← 第 1 轮模型调用前：读 active view 拼历史、存 user
      │  └─ MessageConvertAdvisor
      │     └─ ChatModel            ← 返回 assistant(toolCalls + reasoning)
      ├─ SessionMemoryAdvisor       ← 第 2 轮模型调用前：读 active view（已含 assistant 工具调用）、存 tool 结果
      │  └─ MessageConvertAdvisor
      │     └─ ChatModel            ← 返回最终 assistant 文本
      └─ （没有更多工具调用，循环结束）
```

---

## 实用建议

不需要了解所有底层封装，只抓一个原则：

> **看 `xxxAutoConfiguration.java` 和 `xxxAdvisor.java`，不看 builder 链。**

- `AutoConfiguration` 告诉你注册了什么组件
- `Advisor` 告诉你在调用前后插了什么逻辑

比如打开 `SessionMemoryAdvisor.java`，核心就两个方法：

```
before() → 读 active view + PromptHistory 拼历史 → 追加本轮 user/tool 事件
after()  → 聚合 assistant 响应 → 追加 assistant 事件（含 reasoning / toolCalls parts）
```

`SessionTurnAdvisor` 则负责每个 turn 开头/结尾的“补悬空工具调用 + 压缩”。看完就破案了，不需要钻 builder 链。

项目里的具体装配入口是 `core/ChatClientService.java` 的 `getChatClient(...)`；每个组件实际做了什么见 [`chat-context-mechanism.md`](chat-context-mechanism.md)。

---

## 承认

Spring AI 在这点上确实做得不够好——文档没有把这层抽象讲透，导致新手看到 builder 链以为要理解每一环才能用。实际上只需要理解 **Advisor = 中间件** 这一个心智模型，就能推演出整个流程。

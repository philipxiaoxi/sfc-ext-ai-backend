package com.sfc.ai.core;

import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.core.adapter.LlmChatAdapterRegistry;
import com.sfc.ai.core.advisor.MessageConvertAdvisor;
import com.sfc.ai.core.media.MediaMessageHydrator;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.tool.CommonTools;
import com.sfc.common.utils.SfcStringUtils;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * AI 聊天客户端服务，用于根据 LLM 提供商和模型配置构建 {@link ChatClient} 实例。
 * <p>
 * 会话记忆由 Spring AI Session API 提供：{@link SessionAdvisors} 同时构建
 * {@code SessionTurnAdvisor}（会话生命周期、悬空工具调用兜底、压缩）与
 * {@code SessionMemoryAdvisor}（每轮历史注入与消息持久化），并显式保留
 * {@link ToolCallingAdvisor} 与 {@link MessageConvertAdvisor}。
 * <p>
 * Advisor 链按 order 升序由外到内依次执行：
 * <ol>
 *   <li>{@code SessionTurnAdvisor}（order = {@code HIGHEST_PRECEDENCE + 200}）：每次
 *       ChatClient 调用执行一次</li>
 *   <li>{@link ToolCallingAdvisor}（order = {@code HIGHEST_PRECEDENCE + 300}）：
 *       工具调用循环；{@code conversationHistoryEnabled(false)}，每轮历史由记忆层重建</li>
 *   <li>{@code SessionMemoryAdvisor}（order = {@code HIGHEST_PRECEDENCE + 1000}）：
 *       位于工具循环内层，每轮模型调用前注入会话历史并持久化用户/工具/助手消息</li>
 *   <li>{@link MessageConvertAdvisor}（order = 1）：必须位于
 *       {@code SessionMemoryAdvisor} 内层（{@code 1 > HIGHEST_PRECEDENCE + 1000}），
 *       确保每轮都能对包含会话历史的消息做厂商特定预处理</li>
 * </ol>
 * 会话压缩使用 20 轮触发、保留最近 10 个完整轮次的窗口策略，响应完成后异步执行。
 */
public class ChatClientService {

    /** 写入会话 metadata 的 Agent 名称。 */
    private static final String AGENT_NAME = "sfc-ai-service";

    /** 压缩触发阈值：会话非合成用户轮次数超过该值时触发压缩。 */
    private static final int COMPACTION_TRIGGER_TURNS = 20;

    /** 压缩后保留的最近完整轮次数。 */
    private static final int COMPACTION_RETAIN_TURNS = 10;

    /** 适配器注册表，用于按提供商适配器标识创建 {@link ChatModel}。 */
    private final LlmChatAdapterRegistry adapterRegistry;

    /** 内建通用工具集。 */
    private final CommonTools commonTools;

    /** 模型调用前按附件引用装配媒体的组件。 */
    private final MediaMessageHydrator mediaMessageHydrator;

    /**
     * 会话记忆相关的 Advisor 列表（{@code SessionTurnAdvisor} 与 {@code SessionMemoryAdvisor}）。
     * 构造时创建一次，线程安全且可在多次 ChatClient 构建间复用。
     */
    private final List<Advisor> sessionAdvisors;

    /**
     * 创建聊天客户端服务。
     *
     * @param adapterRegistry 适配器注册表
     * @param commonTools     内建通用工具集
     * @param sessionService  Spring AI 会话服务，用于构建会话记忆 Advisor
     * @param mediaMessageHydrator 模型调用前媒体装配组件
     */
    public ChatClientService(LlmChatAdapterRegistry adapterRegistry, CommonTools commonTools,
                             SessionService sessionService, MediaMessageHydrator mediaMessageHydrator) {
        this.adapterRegistry = adapterRegistry;
        this.commonTools = commonTools;
        this.mediaMessageHydrator = mediaMessageHydrator;
        this.sessionAdvisors = SessionAdvisors.builder(sessionService)
                .compaction(new TurnCountTrigger(COMPACTION_TRIGGER_TURNS),
                        WindowCompactionStrategy.builder().lastTurns(COMPACTION_RETAIN_TURNS).build())
                .asyncCompaction(true)
                .memory(memory -> memory.messageFilter(ChatClientService::shouldPersistSessionMessage))
                .build();
    }

    /**
     * 获取一个配置好的 ChatClient 实例，允许外部通过 {@link Consumer} 自定义 Builder
     * （如注册工具、添加 Advisors 等）。
     *
     * @param llmProvider         LLM 提供商配置（含 API Key、地址、适配器标识等）
     * @param model               使用的模型配置（含模型 ID）
     * @param conversationId      会话 ID，作为 Spring AI Session 的 sessionId 区分不同对话
     * @param uid                 会话所属用户 uid，写入 Session metadata 的 principalName；无法确定时为 null
     * @param adapter             聊天适配器，用于消息预处理
     * @param toolCallingManager  工具调用管理器，用于 {@link ToolCallingAdvisor} 的工具执行循环；
     *                            由调用方提供以注入生命周期通知逻辑（如 {@code SfcToolCallingManager}）
     * @param builderConsumer     Builder 自定义回调，可为 null；在此回调中可调用
     *                            {@link ChatClient.Builder#defaultTools(Object...)} 等注册工具
     * @return 配置完成的 ChatClient 实例
     */
    public ChatClient getChatClient(LlmProvider llmProvider, LlmModel model, String conversationId, Long uid,
                                      LlmChatAdapter adapter, ToolCallingManager toolCallingManager,
                                      Consumer<ChatClient.Builder> builderConsumer) {
        ChatModel chatModel = adapterRegistry.getAdapter(llmProvider.getAdapter())
                .createChatModel(llmProvider, model);

        ToolCallingAdvisor toolCallingAdvisor = ToolCallingAdvisor.builder()
                .toolCallingManager(toolCallingManager)
                .conversationHistoryEnabled(false)
                .build();

        // 链内按 order 升序（外→内）执行：
        // SessionTurnAdvisor(MIN+200) → ToolCallingAdvisor(MIN+300)
        // → SessionMemoryAdvisor(MIN+1000) → MessageConvertAdvisor(order=1)。
        // MessageConvertAdvisor 必须保持在 SessionMemoryAdvisor 内层（1 > MIN+1000），
        // 这样它才能看到每轮由 memory 注入的历史消息；不要调小它的 order。
        List<Advisor> advisors = new ArrayList<>(sessionAdvisors.size() + 2);
        advisors.add(toolCallingAdvisor);
        advisors.addAll(sessionAdvisors);
        advisors.add(new MessageConvertAdvisor(adapter, mediaMessageHydrator));

        ChatClient.Builder builder = ChatClient.builder(chatModel)
                .defaultAdvisors(advisors.toArray(Advisor[]::new));
        // 会话 ID 上下文：SessionAdvisors.session 的 key 与 MemoryAdvisor.CONVERSATION_ID 相同
        builder.defaultAdvisors(SessionAdvisors.session(conversationId));
        // Session metadata 仅在会话首次创建时生效：记录 owner 与 agent 信息
        Map<String, Object> sessionMetadata = new HashMap<>();
        if (uid != null) {
            sessionMetadata.put(SessionAttributes.PRINCIPAL_NAME, String.valueOf(uid));
        }
        sessionMetadata.put(SessionAttributes.AGENT_NAME, AGENT_NAME);
        sessionMetadata.put(SessionAttributes.AGENT_MODEL, model.getModelId());
        builder.defaultAdvisors(advisorSpec -> advisorSpec.param(
                SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, sessionMetadata));

        if (builderConsumer != null) {
            builderConsumer.accept(builder);
        }

        return builder.build();
    }

    /**
     * 获取一个配置好的 ChatClient 实例（内部已合并内建工具与额外工具）。
     *
     * @param llmProvider        LLM 提供商配置（含 API Key、地址、适配器标识等）
     * @param model              使用的模型配置（含模型 ID）
     * @param conversationId     会话 ID，作为 Spring AI Session 的 sessionId 区分不同对话
     * @param uid                会话所属用户 uid，写入 Session metadata 的 principalName；无法确定时为 null
     * @param adapter            聊天适配器，用于消息预处理
     * @param toolCallingManager 工具调用管理器
     * @param extraTools         额外注入的工具回调（如动态注册的工具），与 commonTools 合并
     * @return 配置完成的 ChatClient 实例
     */
    public ChatClient getChatClient(LlmProvider llmProvider, LlmModel model, String conversationId, Long uid,
                                      LlmChatAdapter adapter, ToolCallingManager toolCallingManager,
                                      Object... extraTools) {
        // 合并内建工具与额外工具
        List<Object> allTools = new ArrayList<>();
        allTools.add(commonTools);
        Collections.addAll(allTools, extraTools);

        return getChatClient(llmProvider, model, conversationId, uid, adapter, toolCallingManager,
                builder -> builder.defaultTools(allTools.toArray()));
    }

    /**
     * 判断一条消息是否应写入会话日志。
     * <p>
     * 在 Spring AI 默认 {@code MessageFilter.skipEmptyMessages()} 规则的基础上补充：仅含
     * reasoning 的助手消息同样保留，确保思考内容通过原生 {@code ReasoningPart} 持久化。
     * 带工具调用或工具结果的消息由 {@code SessionMemoryAdvisor} 无条件保存，不经过本判断。
     *
     * @param message 待写入的消息
     * @return true 表示应写入会话日志
     */
    private static boolean shouldPersistSessionMessage(Message message) {
        if (!(message instanceof AssistantMessage assistant)) {
            return true;
        }
        return SfcStringUtils.hasText(assistant.getText())
                || assistant.getReasoning().stream().anyMatch(part -> SfcStringUtils.hasText(part.text()))
                || assistant.hasToolCalls()
                || !CollectionUtils.isEmpty(assistant.getMedia());
    }
}

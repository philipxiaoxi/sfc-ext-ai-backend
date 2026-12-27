package com.sfc.ai.core;

import com.sfc.ai.constant.AiTurnStatus;
import com.sfc.ai.constant.LlmMessageType;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.core.advisor.TokenUsageAdvisor;
import com.sfc.ai.core.channel.MessageChannel;
import com.sfc.ai.core.media.MediaCapabilitySupport;
import com.sfc.ai.core.media.MediaConversationSupport;
import com.sfc.ai.core.media.MediaInputPolicyRegistry;
import com.sfc.ai.core.media.MediaMessageSupport;
import com.sfc.ai.core.media.MediaTurnBudget;
import com.sfc.ai.core.mcp.McpClientManager;
import com.sfc.ai.core.session.AiTurnRecordService;
import com.sfc.ai.core.tool.FallbackToolCallbackResolver;
import com.sfc.ai.core.tool.PendingApproval;
import com.sfc.ai.core.tool.SensitiveToolRegistry;
import com.sfc.ai.core.tool.SfcToolCallingManager;
import com.sfc.ai.core.tool.ToolProvider;
import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.chat.message.LlmResponse;
import com.sfc.ai.model.chat.payload.ChatPayload;
import com.sfc.ai.model.chat.payload.DonePayload;
import com.sfc.ai.model.chat.payload.TextPayload;
import com.sfc.ai.model.chat.payload.UsageUpdatePayload;
import com.sfc.ai.model.chat.session.AiTokenUsage;
import com.sfc.ai.model.chat.session.AiTurnTerminal;
import com.sfc.ai.model.media.MediaAttachmentRef;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.ai.service.AiConversationService;
import com.sfc.ai.service.AiAttachmentService;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.UserPrincipal;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import reactor.core.publisher.Flux;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * CHAT 请求执行器。
 * <p>
 * 无状态 Spring Bean，承担一次 CHAT 请求的全流程：解析模型、构造 ChatClient、
 * 触发首聊标题副作用、订阅 LLM 流式响应并通过 {@link MessageChannel} 下发。
 * 调用方负责提供单连接的有状态上下文（{@link SessionContext}、{@link ToolExecutionManager}、
 * 已注册的客户端中介工具 Map）。本类不持有任何 per-conn 状态。
 */
@Slf4j
@RequiredArgsConstructor
public class ChatRunner {

    private static final String SYSTEM_PROMPT_PREFIX =
            "你的咸鱼云网盘 AI 助手，可以帮助用户整理网盘、查找文件。当前用户用户名为: ";

    /**
     * 网盘文件与文件夹引用令牌的提示词，约束模型识别用户引用并复用同一令牌引用网盘内容。
     */
    private static final String FILE_REFERENCE_PROMPT = """

            ## 网盘文件与文件夹引用
            用户消息中可能出现形如 <sfcfile://public/完整路径> 或 <sfcfile://private/完整路径> 的引用令牌：
            - public 表示公共网盘，private 表示当前用户的私人网盘；
            - 令牌中的路径是从对应网盘根目录开始的完整路径，以 / 开头并包含名称；路径以 / 结尾表示引用文件夹本身（如 <sfcfile://public/新建文件夹/>），否则表示文件。
            引用令牌表示用户希望关注或引用的网盘文件或文件夹。请直接使用网盘工具查看、读取或处理对应的文件或目录，不要让用户重新上传，也不要尝试把整个文件夹当作文件下载。
            当你的回复需要提及网盘中的具体文件或文件夹时，请使用同样的令牌格式高亮引用，例如文件 <sfcfile://private/文档/报告.pdf>、文件夹 <sfcfile://private/文档/>。
            令牌中的路径必须来自用户消息中的引用令牌或网盘工具返回的真实目录与名称（完整路径 = 所在目录路径 + "/" + 名称），不得编造不存在的路径；提及用户已经引用的文件或文件夹时优先原样复用其令牌。引用文件夹时路径必须以 / 结尾。
            若路径中包含字符 <、>、%，请分别写作 %3C、%3E、%25。
            """;

    private final LlmResolver llmResolver;
    private final ChatClientService chatClientService;
    private final ToolProvider toolProvider;
    private final ConversationTitleGenerator titleGenerator;
    private final SensitiveToolRegistry sensitiveToolRegistry;
    private final AiConversationService aiConversationService;
    private final AiTurnRecordService turnRecordService;
    private final McpClientManager mcpClientManager;
    private final AiAttachmentService attachmentService;
    private final MediaInputPolicyRegistry mediaInputPolicyRegistry;
    private final MediaCapabilitySupport mediaCapabilitySupport;
    private final MediaConversationSupport mediaConversationSupport;

    /**
     * 执行一次 CHAT 请求的全流程。
     * <p>
     * 调用方必须保证传入的 {@code sessionContext} 已经存在会话且未停止。
     *
     * @param chatData              客户端 CHAT payload
     * @param channel               下行消息通道
     * @param sessionContext        单连接会话状态
     * @param toolExecutionManager  工具执行管理（用于构造 {@link SfcToolCallingManager}）
     * @param registeredTools       当前连接已注册的客户端中介工具集合（只读）
     * @param config                Agent 执行器配置（包含 {@code autoGenerateTitle} 等开关）
     * @param pendingOps            待批准的操作列表（由调用方传入，避免重复创建）
     */
    public void run(ChatPayload chatData,
                    MessageChannel channel,
                    SessionContext sessionContext,
                    ToolExecutionManager toolExecutionManager,
                    Map<String, ToolCallback> registeredTools,
                    AgentExecutorConfig config,
                    List<PendingApproval> pendingOps) {

        // 1. 解析模型（校验失败抛 JsonException，由 AgentExecutor 捕获发 error）
        LlmResolver.LlmContext ctx = llmResolver.resolve(
                chatData.getModelId(), sessionContext.getUser());

        String userContent = chatData.getContent();
        List<MediaAttachmentRef> attachmentRefs = Optional.ofNullable(chatData.getAttachments())
                .orElseGet(List::of)
                .stream()
                .filter(Objects::nonNull)
                .toList();

        if (!SfcStringUtils.hasText(userContent) && attachmentRefs.isEmpty()) {
            throw new SfcJsonException(400, "聊天内容与附件不能同时为空");
        }

        String conversationId = sessionContext.getConversationId();
        // 1.1 在产生标题、时间戳等副作用前校验媒体能力，并确认会话既有上下文可由当前模型继续处理。
        Set<MediaModality> requestedModalities = attachmentRefs
                .stream()
                .map(ref -> mediaInputPolicyRegistry.require(ref.getModality()).modality())
                .collect(Collectors.toSet());
        mediaCapabilitySupport.validateExplicitMedia(ctx.model(), ctx.adapter(), requestedModalities);
        mediaCapabilitySupport.validateActiveContext(ctx.model(), ctx.adapter(),
                mediaConversationSupport.getActiveModalities(conversationId));

        // 1.2 解析并绑定本轮显式附件（网盘图片在此复制进 AttachStorage，本地上传附件在此绑定会话）。
        MediaTurnBudget mediaTurnBudget = new MediaTurnBudget(mediaInputPolicyRegistry);
        UserPrincipal currentUser = sessionContext.getUser();
        List<AiAttachment> resolvedAttachments = attachmentService.resolveForTurn(
                attachmentRefs, conversationId, currentUser, mediaTurnBudget);
        List<MediaAttachmentVo> attachmentVos = resolvedAttachments.stream()
                .map(MediaAttachmentVo::from)
                .toList();

        // 2. 收到用户消息后立即刷新会话目录的 updateAt，使对话列表尽快按最近活跃排序；
        //    若目录记录尚不存在（异常情况）仅告警，不阻断本次对话。
        boolean isFirstChat = sessionContext.isFirstChat();
        sessionContext.markFirstChatDone();
        try {
            aiConversationService.updateUpdateAt(conversationId);
        } catch (Exception e) {
            log.warn("更新对话记录时间失败，conversationId={}", conversationId, e);
        }
        // 2.1 首聊标题副作用（先记录 isFirstChat，再 mark，再 fire；保留原 handleChat 顺序）
        CompletableFuture<?> titleFuture;
        if (isFirstChat) {
            String titleSource = SfcStringUtils.hasText(userContent) ? userContent : "用户发送了图片";
            titleFuture = titleGenerator.fireIfNew(channel, sessionContext, titleSource, ctx, config.isAutoGenerateTitle());
        } else {
            titleFuture = CompletableFuture.completedFuture(null);
        }
        titleFuture.whenComplete((_, _) -> {
            try {
                aiConversationService.updateUpdateAt(conversationId);
            } catch (Exception e) {
                log.warn("更新对话记录时间失败，conversationId={}", conversationId, e);
            }
        });

        // 3. 计时起点（与原 handleChat 一致：adapter 解析后即捕获，覆盖工具聚合+ChatClient 构造+订阅响应全过程）
        long startTime = System.currentTimeMillis();

        // 4. 工具聚合 + ToolCallingManager
        List<ToolCallback> allTools = new ArrayList<>();
        allTools.addAll(registeredTools.values());
        allTools.addAll(toolProvider.allToolCallbacks());
        if (mediaCapabilitySupport.supports(ctx.model(), ctx.adapter(), MediaModality.IMAGE)) {
            allTools.addAll(toolProvider.imageReadToolCallbacks());
        }
        // 4.1 加载当前用户已启用的 MCP 服务工具（单个 MCP 故障降级跳过并通知前端）
        if (currentUser != null && currentUser.getId() != null) {
            McpClientManager.McpToolResolutionResult mcpResult =
                    mcpClientManager.resolveToolsForUser(currentUser);
            allTools.addAll(mcpResult.callbacks());
            for (String warning : mcpResult.warnings()) {
                TextPayload notice = new TextPayload();
                notice.setContent(warning);
                channel.send(LlmMessageType.SYSTEM_NOTICE, notice);
            }
        }
        SfcToolCallingManager sfcToolCallingManager = new SfcToolCallingManager(
                new FallbackToolCallbackResolver(),
                DefaultToolExecutionExceptionProcessor.builder().build(),
                toolExecutionManager, channel, currentUser,
                sensitiveToolRegistry, pendingOps,
                config.isFullAuthMode(),
                sessionContext.getConversationId(),
                mediaTurnBudget,
                sessionContext.getTurnGroupTracker());

        // 5. ChatClient 构造（接入 Spring AI Session 记忆与每步 LLM 调用的 Token 采集 Advisor）
        TokenUsageAdvisor tokenUsageAdvisor = new TokenUsageAdvisor(ctx.adapter(), callUsage -> {
            AiTokenUsage cumulative = sessionContext.getTurnUsageTracker().recordCallUsage(callUsage);
            if (cumulative != null && !sessionContext.isStopped()) {
                channel.send(LlmMessageType.USAGE_UPDATE, cumulative.toPayload());
            }
        });
        ChatClient chatClient = chatClientService.getChatClient(
                ctx.provider(), ctx.model(), sessionContext.getConversationId(),
                currentUser == null ? null : currentUser.getId(),
                ctx.adapter(),
                sfcToolCallingManager,
                builder -> builder
                        .defaultTools(allTools.toArray())
                        .defaultAdvisors(tokenUsageAdvisor)
        );

        sessionContext.startChat(startTime, ctx.model().getModelId());

        // 6. 订阅流（与原 AgentExecutor.handleChat 顺序 1:1 平移，不重排算子）
        // 用户名经 SfcCurrentUserSupport 取展示名：微服务侧身份只有 uid 时不会 NPE，退化为 "uid:<id>"
        UserMessage userMessage = MediaMessageSupport.buildUserMessage(userContent, attachmentVos);
        Prompt prompt = Prompt.builder()
                .messages(SystemMessage.builder()
                                .text(SYSTEM_PROMPT_PREFIX
                                        + SfcCurrentUserSupport.displayName(sessionContext.getUser())
                                        + FILE_REFERENCE_PROMPT)
                                .build(),
                        userMessage)
                .build();
        sessionContext.setDisposable(chatClient.prompt(prompt)
                .stream()
                .chatResponse()
                .filter(msg -> !msg.getResults().isEmpty())
                .flatMap(msg -> Flux.fromStream(msg.getResults().stream()))
                .map(msg -> toLlmResponse(ctx.adapter(), msg))
                .filter(ChatRunner::hasContent)
                .doOnError(throwable -> {
                    if (sessionContext.isStopped()) {
                        return;
                    }
                    AiTurnTerminal terminal = sessionContext.claimTerminal(
                            AiTurnStatus.FAILED, "LLM 响应流处理过程中出错");
                    if (terminal != null) {
                        turnRecordService.recordFinished(sessionContext.getConversationId(), terminal);
                        channel.sendError("LLM 响应流处理过程中出错: " + throwable.getMessage());
                    }
                    log.error("ai 消息发送出错", throwable);
                })
                .doOnComplete(() -> {
                    if (sessionContext.isStopped()) {
                        return;
                    }
                    AiTurnTerminal terminal = sessionContext.claimTerminal(AiTurnStatus.COMPLETED, "已完成");
                    if (terminal != null) {
                        turnRecordService.recordFinished(sessionContext.getConversationId(), terminal);
                        DonePayload donePayload = new DonePayload();
                        donePayload.setReason(terminal.reason());
                        donePayload.setModelId(terminal.modelId());
                        donePayload.setTime(terminal.durationMs());
                        donePayload.setStatus(terminal.status());
                        donePayload.setGroupDurations(terminal.groupDurations());
                        donePayload.setUsage(UsageUpdatePayload.from(terminal.usage()));
                        channel.send(LlmMessageType.DONE, donePayload);
                    }
                })
                .subscribe(response -> {
                    if (response.getType() == LlmMessageType.TEXT
                            && response.getData() instanceof TextPayload textPayload) {
                        sessionContext.getTurnGroupTracker()
                                .onTextPayload(textPayload, System.currentTimeMillis());
                    }
                    channel.send(response.getType(), response.getData());
                }));
    }

    /**
     * 将一条流式响应消息转换为 {@link LlmResponse}，含正文与 reasoning 内容。
     *
     * @param adapter 当前 LLM 适配器，用于提取 reasoning 内容
     * @param msg     流式响应中单条 Generation（含 AssistantMessage 输出）
     * @return 封装为 {@code LlmMessageType.TEXT} 的 LlmResponse
     */
    private static LlmResponse toLlmResponse(LlmChatAdapter adapter, Generation msg) {
        String text = msg.getOutput().getText();
        String reasoningContent = adapter.extractReasoningContent(msg.getOutput());
        TextPayload textPayload = new TextPayload();
        textPayload.setContent(text);
        textPayload.setReasoningContent(reasoningContent);
        LlmResponse llmResp = new LlmResponse();
        llmResp.setType(LlmMessageType.TEXT);
        llmResp.setData(textPayload);
        return llmResp;
    }

    /**
     * 过滤掉既无正文又无 reasoning 的响应。
     *
     * @param response 待过滤的 LlmResponse
     * @return true 表示响应有内容可继续下发；false 表示应丢弃
     */
    private static boolean hasContent(LlmResponse response) {
        TextPayload data = (TextPayload) response.getData();
        return SfcStringUtils.hasText(data.getContent())
                || SfcStringUtils.hasText(data.getReasoningContent());
    }
}

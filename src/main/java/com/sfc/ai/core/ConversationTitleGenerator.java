package com.sfc.ai.core;

import com.sfc.ai.constant.LlmMessageType;
import com.sfc.ai.core.LlmResolver.LlmContext;
import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.core.adapter.LlmChatAdapterRegistry;
import com.sfc.ai.core.channel.MessageChannel;
import com.sfc.ai.model.chat.payload.TitleUpdatePayload;
import com.sfc.ai.model.po.LlmModel;
import com.sfc.ai.model.po.LlmProvider;
import com.sfc.ai.service.AiConversationService;
import com.sfc.common.model.UserPrincipal;
import java.util.concurrent.CompletableFuture;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

/**
 * 对话标题生成器。
 * <p>
 * 负责根据用户首条聊天消息内容，通过 LLM 自动生成对话标题，
 * 并更新已存在的会话目录记录（由 START_SESSION 创建）的标题，同时向客户端推送标题更新消息。
 */
@Slf4j
@RequiredArgsConstructor
public class ConversationTitleGenerator {

    private final LlmChatAdapterRegistry adapterRegistry;
    private final AiConversationService aiConversationService;

    /**
     * 若启用且为首聊，异步发起标题生成并回写 Future 到 {@link SessionContext}；否则无操作。
     * <p>
     * 内部使用 {@link CompletableFuture#runAsync(Runnable)} 触发，
     * {@code generate} 抛出的异常会被吞掉仅记日志，不影响主流程；
     * 生成的 Future 通过 {@link SessionContext#setTitleFuture(CompletableFuture)} 回写，
     * 以便中断时被 {@link SessionContext#dispose()} 取消。
     * 匿名会话（{@link SessionContext#getUser()} 为 null）同样生成标题，此时 uid 传 null。
     *
     * @param channel             消息通道，用于推送标题更新
     * @param sessionContext      当前会话上下文，用于读取 conversationId / user 与回写 Future
     * @param userContent         用户首条消息内容
     * @param ctx                 LLM 调用上下文（用于构造 bare client）
     * @param autoGenerateTitle   是否启用首聊自动生成标题
     *                            （由上游 {@code AgentExecutorConfig} 透传；
     *                             子 Agent 体系可置 false 以跳过标题生成）
     * @return 标题生成任务；未启用自动生成标题时返回已完成的 Future
     */
    public CompletableFuture<Void> fireIfNew(MessageChannel channel,
                                             SessionContext sessionContext,
                                             String userContent,
                                             LlmContext ctx,
                                             boolean autoGenerateTitle) {
        if (!autoGenerateTitle) {
            return CompletableFuture.completedFuture(null);
        }
        // 在进入异步线程前取值：匿名连接 user 可为 null；也避免异步执行期间会话被清理后取值 NPE
        UserPrincipal user = sessionContext.getUser();
        Long uid = user == null ? null : user.getId();
        String conversationId = sessionContext.getConversationId();
        CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
            try {
                generate(channel, conversationId, uid, userContent, ctx.provider(), ctx.model());
            } catch (Exception e) {
                log.error("生成对话标题失败", e);
            }
        });
        sessionContext.setTitleFuture(future);
        return future;
    }

    /**
     * 根据用户首条消息生成对话标题。
     *
     * @param channel        消息通道，用于推送标题更新
     * @param conversationId 会话 ID
     * @param uid            用户 ID；匿名会话为 null（目录记录已存在时仅更新标题，缺失时兜底 ensure 也接受 null）
     * @param userContent    用户首条消息内容
     * @param provider       LLM 提供商
     * @param model          LLM 模型
     */
    public void generate(MessageChannel channel,
                         String conversationId,
                         Long uid,
                         String userContent,
                         LlmProvider provider,
                         LlmModel model) {
        try {
            LlmChatAdapter adapter = adapterRegistry.getAdapter(provider.getAdapter());
            ChatModel chatModel = adapter.createChatModel(provider, model);
            ChatClient bareClient = ChatClient.builder(chatModel).build();

            String title = bareClient.prompt()
                    .user("用20个字符以内总结以下消息：" + userContent)
                    .call()
                    .content();

            if (title == null || title.isBlank()) {
                title = "新对话";
            }

            // 仅更新既有目录记录的 title，不新建实体、不覆盖 uid 等其他字段，避免唯一键冲突
            boolean updated = aiConversationService.updateTitle(conversationId, title);
            if (!updated) {
                // 兜底：目录记录意外缺失时并发安全地补建，再写入标题
                log.warn("更新对话标题时未找到会话目录记录，将补建后重试: conversationId={}", conversationId);
                aiConversationService.ensureConversation(conversationId, uid);
                updated = aiConversationService.updateTitle(conversationId, title);
            }
            if (!updated) {
                log.warn("更新对话标题失败，跳过 TITLE_UPDATE 推送: conversationId={}", conversationId);
                return;
            }

            TitleUpdatePayload titlePayload = new TitleUpdatePayload();
            titlePayload.setTitle(title);
            titlePayload.setConversationId(conversationId);
            channel.send(LlmMessageType.TITLE_UPDATE, titlePayload);
        } catch (Exception e) {
            log.error("生成对话标题失败", e);
        }
    }
}

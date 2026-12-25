package com.sfc.ai.core;

import com.sfc.ai.constant.AiTurnStatus;
import com.sfc.ai.core.session.AiTurnGroupTracker;
import com.sfc.ai.core.session.AiTurnUsageTracker;
import com.sfc.ai.model.chat.session.AiTurnTerminal;
import com.sfc.ai.model.chat.session.ChatSession;
import com.sfc.common.model.UserPrincipal;
import lombok.Getter;
import lombok.Setter;
import reactor.core.Disposable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 会话执行上下文。
 * <p>
 * 封装单次 WebSocket 连接生命周期内的可变状态：
 * <ul>
 *   <li>会话状态（{@link ChatSession}）</li>
 *   <li>LLM 响应流句柄（{@link Disposable}）</li>
 *   <li>异步标题生成 Future</li>
 *   <li>单轮计时与终态的一次性领取标记</li>
 * </ul>
 * 提供统一的 {@link #dispose()} 方法释放所有资源。
 */
public class SessionContext {

    @Getter
    private ChatSession chatSession;

    @Setter
    private Disposable disposable;

    @Setter
    private CompletableFuture<?> titleFuture;

    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final AtomicBoolean turnActive = new AtomicBoolean(false);

    /** 当前轮次的计时起点（毫秒时间戳）。 */
    private volatile long chatStartedAt;

    /** 当前轮次使用的模型标识。 */
    private volatile String chatModelId;

    /** 当前轮次的连续折叠组计时器。
     * -- GETTER --
     *  获取当前连接的折叠组计时器。
     *
     * @return 在连接生命周期内复用、每轮开始时重置的计时器
     */
    @Getter
    private final AiTurnGroupTracker turnGroupTracker = new AiTurnGroupTracker();

    /**
     * 当前轮次的 Token 用量累计跟踪器，按连接复用并在每轮开始时重置。
     */
    @Getter
    private final AiTurnUsageTracker turnUsageTracker = new AiTurnUsageTracker();

    // ── 会话生命周期 ──

    /**
     * 初始化新会话。
     *
     * @param sessionId 会话 ID
     * @param user      当前认证用户
     * @param isNew     是否首次对话
     */
    public void startSession(String sessionId, UserPrincipal user, boolean isNew) {
        this.chatSession = new ChatSession(sessionId, user, isNew);
    }

    /**
     * 当前是否已存在有效会话。
     */
    public boolean hasSession() {
        return chatSession != null;
    }

    public String getConversationId() {
        return chatSession.getSessionId();
    }

    public UserPrincipal getUser() {
        return chatSession.getUser();
    }

    public boolean isFirstChat() {
        return chatSession.isFirstChat();
    }

    public void markFirstChatDone() {
        chatSession.markFirstChatDone();
    }

    // ── 单次 CHAT 流状态 ──

    /**
     * 重置 CHAT 流状态标记，准备发起新的 LLM 请求。
     *
     * @param startedAt 本轮计时起点（毫秒时间戳）
     * @param modelId   本轮使用的模型标识
     */
    public void startChat(long startedAt, String modelId) {
        stopped.set(false);
        chatStartedAt = startedAt;
        chatModelId = modelId;
        turnGroupTracker.reset();
        turnUsageTracker.reset();
        turnActive.set(true);
    }

    /**
     * 标记为已停止，用于抑制 doOnError 中的错误通知。
     */
    public void stop() {
        stopped.set(true);
    }

    /**
     * 是否已被用户或系统停止。
     */
    public boolean isStopped() {
        return stopped.get();
    }

    /**
     * 以原子方式领取当前轮次的唯一终态，并冻结耗时快照。
     *
     * <p>正常完成、异常、用户停止和连接关闭可能并发到达，只有最先成功领取的
     * 调用方可以写入终态记录并发送对应的完成通知。
     *
     * @param status 领取到的终态
     * @param reason 面向用户的结束原因
     * @return 冻结的轮次结果；本轮没有活动任务或已被其他路径结束时返回 null
     */
    public AiTurnTerminal claimTerminal(AiTurnStatus status, String reason) {
        if (!turnActive.compareAndSet(true, false)) {
            return null;
        }
        long now = System.currentTimeMillis();
        long durationMs = Math.max(0, now - chatStartedAt);
        return new AiTurnTerminal(status, durationMs, chatModelId, reason,
                turnGroupTracker.finish(now), turnUsageTracker.finish());
    }

    // ── 统一资源释放 ──

    /**
     * 释放所有与当前会话相关的资源（响应流、异步任务）。
     * 调用后可通过 {@link #clearSession()} 清除会话引用。
     */
    public void dispose() {
        if (disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
        }
        if (titleFuture != null && !titleFuture.isDone()) {
            titleFuture.cancel(true);
        }
    }

    /**
     * 清除会话引用。通常在 {@link #dispose()} 之后且不再需要会话数据时调用。
     */
    public void clearSession() {
        this.chatSession = null;
    }
}

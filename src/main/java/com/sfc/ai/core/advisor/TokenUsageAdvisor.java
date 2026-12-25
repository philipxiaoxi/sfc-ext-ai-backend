package com.sfc.ai.core.advisor;

import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.model.chat.session.AiTokenUsage;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 采集每次 LLM 调用 Token 用量的 Advisor。
 *
 * <p>order 固定为 {@code 2}，位于 {@code ToolCallingAdvisor} 与 {@code MessageConvertAdvisor}
 * 内层，确保工具调用循环中的每一次真实 LLM 子请求都会经过本 Advisor。
 *
 * <p>流式响应中部分厂商将 {@code usage} 放在末尾 {@code choices=[]} 的空内容帧中，
 * 且同一调用内可能出现多帧增量或重复上报。本 Advisor 在单次流内持续合并观测到的最大
 * 用量快照，并在流结束、异常或取消时幂等结算一次（严格早于下游 {@code doOnComplete} /
 * {@code doOnError} 执行），避免重复累加或丢失尾帧统计。
 */
public class TokenUsageAdvisor implements CallAdvisor, StreamAdvisor {

    /** 当前 LLM 适配器，用于兼容提取各厂商的缓存命中输入 token。 */
    private final LlmChatAdapter adapter;

    /** 单次 LLM 调用结算完成后的用量回调。 */
    private final Consumer<AiTokenUsage> usageConsumer;

    /**
     * 构造 Token 用量采集 Advisor。
     *
     * @param adapter       当前请求使用的聊天适配器
     * @param usageConsumer 单次 LLM 调用结束时的用量消费回调
     */
    public TokenUsageAdvisor(LlmChatAdapter adapter, Consumer<AiTokenUsage> usageConsumer) {
        this.adapter = adapter;
        this.usageConsumer = usageConsumer;
    }

    @Override
    public @NonNull ChatClientResponse adviseCall(@NonNull ChatClientRequest request, @NonNull CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        AiTokenUsage usage = extractUsage(response);
        if (usage != null && usage.hasUsage()) {
            usageConsumer.accept(usage);
        }
        return response;
    }

    @Override
    public @NonNull Flux<ChatClientResponse> adviseStream(@NonNull ChatClientRequest request, @NonNull StreamAdvisorChain chain) {
        AtomicReference<AiTokenUsage> latestUsage = new AtomicReference<>();
        AtomicBoolean settled = new AtomicBoolean(false);
        Runnable settleOnce = () -> {
            if (settled.compareAndSet(false, true)) {
                AiTokenUsage usage = latestUsage.get();
                if (usage != null && usage.hasUsage()) {
                    usageConsumer.accept(usage);
                }
            }
        };

        return chain.nextStream(request)
                .doOnNext(response -> captureStreamUsage(response, latestUsage))
                .doOnComplete(settleOnce)
                .doOnError(error -> settleOnce.run())
                .doOnCancel(settleOnce);
    }

    @Override
    public @NonNull String getName() {
        return TokenUsageAdvisor.class.getSimpleName();
    }

    @Override
    public int getOrder() {
        return 2;
    }

    /**
     * 在单次流式调用内更新最新观测到的用量快照，兼容多帧拆分或重复上报。
     *
     * @param response    当前流式响应帧
     * @param latestUsage 单次流内的用量持有者
     */
    private void captureStreamUsage(ChatClientResponse response, AtomicReference<AiTokenUsage> latestUsage) {
        AiTokenUsage current = extractUsage(response);
        if (current == null || !current.hasUsage()) {
            return;
        }
        latestUsage.updateAndGet(previous -> {
            if (previous == null) {
                return current;
            }
            long input = Math.max(previous.inputTokens(), current.inputTokens());
            long cachedInput = Math.max(previous.cachedInputTokens(), current.cachedInputTokens());
            long output = Math.max(previous.outputTokens(), current.outputTokens());
            return new AiTokenUsage(input, cachedInput, output, input + output);
        });
    }

    /**
     * 从单条 {@link ChatClientResponse} 中提取标准化 {@link AiTokenUsage}。
     *
     * @param response ChatClient 响应对象
     * @return 有效用量快照；无用量信息时返回 null
     */
    private AiTokenUsage extractUsage(ChatClientResponse response) {
        if (response == null) {
            return null;
        }
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse == null) {
            return null;
        }
        ChatResponseMetadata metadata = chatResponse.getMetadata();
        Usage usage = metadata.getUsage();
        if (usage == null) {
            return null;
        }
        long inputTokens = nonNegativeLong(usage.getPromptTokens());
        long outputTokens = nonNegativeLong(usage.getCompletionTokens());
        long cachedInputTokens = nonNegativeLong(adapter.extractCachedInputTokens(usage));
        if (inputTokens == 0L && outputTokens == 0L && cachedInputTokens == 0L) {
            return null;
        }
        return new AiTokenUsage(inputTokens, cachedInputTokens, outputTokens, inputTokens + outputTokens);
    }

    /**
     * 将可选数字转换为非负 long。
     *
     * @param value 原始数字，可为 null
     * @return 非负 long 值
     */
    private static long nonNegativeLong(Number value) {
        return value == null ? 0L : Math.max(0L, value.longValue());
    }
}

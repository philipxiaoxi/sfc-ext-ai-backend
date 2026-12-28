package com.sfc.ai.core.advisor;

import com.sfc.ai.core.adapter.LlmChatAdapter;
import com.sfc.ai.core.media.MediaMessageHydrator;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.content.Media;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 调用 {@link LlmChatAdapter#preprocessMessages} 对消息列表进行厂商特定预处理的 Advisor。
 * <p>
 * <b>顺序不变量：</b>本 Advisor 的 order 固定为 {@code 1}，必须大于
 * {@code SessionMemoryAdvisor.DEFAULT_ORDER}（{@code Ordered.HIGHEST_PRECEDENCE + 1000}），
 * 因此它位于 {@code SessionMemoryAdvisor} 内层、并在 {@code ToolCallingAdvisor} 的每一轮
 * 模型调用中执行。这样每轮都能在历史消息（含压缩后的活动窗口）注入 prompt 之后再做
 * 厂商预处理。切勿把 order 调小到 {@code SessionMemoryAdvisor.DEFAULT_ORDER} 之下，
 * 否则会跑到记忆 Advisor 外层，首轮历史尚未注入就执行预处理。
 */
public class MessageConvertAdvisor  extends SfcBaseAdvisor {

    private final LlmChatAdapter adapter;

    /** 模型调用前按附件引用装配媒体的组件。 */
    private final MediaMessageHydrator mediaMessageHydrator;

    /** 当前一次 ChatClient 调用内的附件媒体缓存。 */
    private final Map<String, Media> mediaCache = new ConcurrentHashMap<>();

    /**
     * 创建消息转换 Advisor。
     *
     * @param adapter              当前请求使用的聊天适配器
     * @param mediaMessageHydrator 模型调用前媒体装配组件
     */
    public MessageConvertAdvisor(LlmChatAdapter adapter, MediaMessageHydrator mediaMessageHydrator) {
        this.adapter = adapter;
        this.mediaMessageHydrator = mediaMessageHydrator;
    }

    @Override
    public @NonNull ChatClientRequest before(@NonNull ChatClientRequest request, @NonNull AdvisorChain chain) {
        List<Message> messages = mediaMessageHydrator.hydrate(request.prompt().getInstructions(), mediaCache);
        var converted = adapter.preprocessMessages(messages);
        return request.mutate()
                .prompt(request.prompt().mutate().messages(converted).build())
                .build();
    }

    @Override
    public @NonNull ChatClientResponse after(@NonNull ChatClientResponse response, @NonNull AdvisorChain chain) {
        return response;
    }
    @Override
    public int getOrder() {
        return 1;
    }
}

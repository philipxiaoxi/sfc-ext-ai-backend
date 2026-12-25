package com.sfc.ai.controller;

import com.sfc.ai.core.AgentExecutor;
import com.sfc.ai.core.AgentExecutorConfig;
import com.sfc.ai.core.AgentExecutorFactory;
import com.sfc.ai.core.ToolExecutionManager;
import com.sfc.ai.core.channel.WebSocketMessageChannel;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * AI 聊天 WebSocket 处理器（传输层适配器）。
 * <p>
 * 仅参与 Agent 会话的初始化创建与销毁：
 * <ul>
 *   <li>连接建立 → 创建 {@link WebSocketMessageChannel} + AgentExecutor</li>
 *   <li>消息到达 → 转发给 {@link WebSocketMessageChannel#receive(String)}</li>
 *   <li>连接关闭 → 关闭 channel</li>
 * </ul>
 * 不维护任何会话内部状态。
 */
@Slf4j
public class AiChatWebSocketHandler extends TextWebSocketHandler {

    private static final String CHANNEL_KEY = "WS_CHANNEL";
    private static final String EXECUTOR_KEY = "WS_EXECUTOR";

    private final AgentExecutorFactory agentExecutorFactory;

    /** WebSocket 下发工具调用消息时允许携带的参数与结果最大字符数 */
    @Value("${sfc.ai.websocket.max-tool-payload-length:" + ToolExecutionManager.DEFAULT_MAX_TOOL_PAYLOAD_LENGTH + "}")
    private int maxToolPayloadLength = ToolExecutionManager.DEFAULT_MAX_TOOL_PAYLOAD_LENGTH;

    public AiChatWebSocketHandler(AgentExecutorFactory agentExecutorFactory) {
        this.agentExecutorFactory = agentExecutorFactory;
    }

    @Override
    public void afterConnectionEstablished(@NonNull WebSocketSession session) throws Exception {
        super.afterConnectionEstablished(session);
        WebSocketMessageChannel channel = new WebSocketMessageChannel(session);
        AgentExecutorConfig config = new AgentExecutorConfig();
        config.setAutoGenerateTitle(true);
        config.setMaxToolPayloadLength(maxToolPayloadLength);
        AgentExecutor executor = agentExecutorFactory.create(channel, config);
        executor.start();
        session.getAttributes().put(CHANNEL_KEY, channel);
        session.getAttributes().put(EXECUTOR_KEY, executor);
    }

    @Override
    protected void handleTextMessage(@NonNull WebSocketSession wsSession, @NonNull TextMessage message) {
        WebSocketMessageChannel channel =
                (WebSocketMessageChannel) wsSession.getAttributes().get(CHANNEL_KEY);
        if (channel != null) {
            channel.receive(message.getPayload());
        }
    }

    @Override
    public void handleTransportError(@NonNull WebSocketSession session, @NonNull Throwable exception) {
        log.error("WebSocket 传输异常", exception);
    }

    @Override
    public void afterConnectionClosed(@NonNull WebSocketSession session, @NonNull CloseStatus status) {
        log.info("WebSocket 连接已关闭，状态: {}", status);
        AgentExecutor executor = (AgentExecutor) session.getAttributes().remove(EXECUTOR_KEY);
        if (executor != null) {
            executor.close();
        }
        WebSocketMessageChannel channel =
                (WebSocketMessageChannel) session.getAttributes().remove(CHANNEL_KEY);
        if (channel != null) {
            channel.close();
        }
    }
}

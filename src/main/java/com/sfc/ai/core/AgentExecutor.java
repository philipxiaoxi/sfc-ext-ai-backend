package com.sfc.ai.core;

import com.sfc.ai.constant.AiTurnStatus;
import com.sfc.ai.constant.LlmMessageType;
import com.sfc.ai.core.channel.MessageChannel;
import com.sfc.ai.core.session.AiTurnRecordService;
import com.sfc.ai.core.session.SessionToolCallCompensator;
import com.sfc.ai.core.tool.PendingApproval;
import com.sfc.ai.core.tool.RegisteredTool;
import com.sfc.ai.core.tool.SensitiveToolRegistry;
import com.sfc.ai.model.chat.payload.ApprovePayload;
import com.sfc.ai.model.chat.payload.ChatPayload;
import com.sfc.ai.model.chat.payload.DonePayload;
import com.sfc.ai.model.chat.payload.RegisterToolPayload;
import com.sfc.ai.model.chat.payload.SessionAckPayload;
import com.sfc.ai.model.chat.payload.StartSessionPayload;
import com.sfc.ai.model.chat.payload.SwitchModePayload;
import com.sfc.ai.model.chat.payload.TextPayload;
import com.sfc.ai.model.chat.payload.ToolCallAckPayload;
import com.sfc.ai.model.chat.payload.UsageUpdatePayload;
import com.sfc.ai.model.chat.message.UserRequest;
import com.sfc.ai.model.chat.session.AiTurnTerminal;
import com.sfc.ai.model.po.AiConversation;
import com.sfc.ai.service.AiConversationService;
import com.sfc.ai.service.SensitiveToolCallRecordService;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.UserPrincipal;
import com.sfc.common.utils.SfcMapperHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI Agent 执行器默认实现。
 * <p>
 * 仅承担消息路由 / 会话生命周期 / 工具调用协作 / 资源释放。LLM 解析、ChatClient
 * 构造、流式订阅主体逻辑委托给 {@link ChatRunner}；记忆补偿委托给
 * {@link SessionToolCallCompensator}；首聊标题生成按 {@link AgentExecutorConfig#isAutoGenerateTitle()}
 * 透传至 {@link ConversationTitleGenerator}。
 * <p>
 * 持有 {@link MessageChannel} 引用用于消息收发，内部管理 {@link SessionContext}
 * 会话状态与 {@link ToolExecutionManager} 工具执行。
 * <p>
 * 创建后需调用 {@link #start()} 激活执行器，使用完毕后调用 {@link #close()} 释放资源。
 */
@Slf4j
public class AgentExecutor {

    /** 下行消息通道 */
    private final MessageChannel channel;

    /** CHAT 请求执行器（无状态 Spring 服务） */
    private final ChatRunner chatRunner;

    /** 会话悬空工具调用补偿器（无状态 Spring 服务，基于 Spring AI Session API） */
    private final SessionToolCallCompensator compensator;

    /** 轮次终态记录服务，用于历史恢复时还原耗时和结束状态 */
    private final AiTurnRecordService turnRecordService;

    /** 会话目录服务，用于 START_SESSION 时校验 owner、确保目录记录存在 */
    private final AiConversationService aiConversationService;

    /** Agent 执行器配置 */
    private final AgentExecutorConfig config;

    /** 工具执行管理器，per-conn 状态 */
    private final ToolExecutionManager toolExecutionManager;

    /** 会话上下文，per-conn 状态 */
    private final SessionContext sessionContext = new SessionContext();

    /** 当前连接已注册的客户端中介工具集合（key 工具名 → value 工具回调），per-conn 状态 */
    private final Map<String, ToolCallback> registeredTools = new ConcurrentHashMap<>();

    /** 待批准的操作列表（线程安全，执行线程阻塞等待期间由消息处理线程完成决策） */
    private final List<PendingApproval> pendingOperations = Collections.synchronizedList(new ArrayList<>());

    /** 敏感工具注册表 */
    private final SensitiveToolRegistry sensitiveToolRegistry;

    /** 关闭标志位，CAS 保证幂等关闭 */
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    /**
     * 构造 Agent 执行器。
     *
     * @param channel               下行消息通道
     * @param chatRunner            CHAT 请求执行器
     * @param compensator            会话悬空工具调用补偿器
     * @param turnRecordService      轮次终态记录服务
     * @param aiConversationService 会话目录服务
     * @param config                Agent 执行器配置
     * @param sensitiveToolRegistry 敏感工具注册表
     * @param recordService         敏感工具调用记录服务
     */
    public AgentExecutor(MessageChannel channel,
                          ChatRunner chatRunner,
                          SessionToolCallCompensator compensator,
                          AiTurnRecordService turnRecordService,
                          AiConversationService aiConversationService,
                          AgentExecutorConfig config,
                          SensitiveToolRegistry sensitiveToolRegistry,
                          SensitiveToolCallRecordService recordService) {
        this.channel = channel;
        this.chatRunner = chatRunner;
        this.compensator = compensator;
        this.turnRecordService = turnRecordService;
        this.aiConversationService = aiConversationService;
        this.config = config;
        this.sensitiveToolRegistry = sensitiveToolRegistry;
        this.toolExecutionManager = new ToolExecutionManager(recordService, config.getMaxToolPayloadLength());
    }

    /**
     * 启动 Agent 执行器，注册消息通道处理器开始处理请求。
     */
    public void start() {
        stopped.set(false);
        channel.onMessage(this::dispatch);
        channel.onClose(this::onChannelClosed);
        log.debug("Agent 执行器已启动");
    }

    /**
     * 关闭 Agent 执行器，取消所有进行中的操作并清理资源。
     * <p>
     * 幂等方法，多次调用仅首次生效。调用后执行器不再可用。
     */
    public void close() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        log.debug("关闭 Agent 执行器");
        // 先取消响应流订阅，再解除工具/审批阻塞：避免工具被取消后 ToolCallingAdvisor 的下一轮
        // 抢先把“取消异常”写成工具结果，从而让补偿器失去写入中文占位的机会。
        try {
            // 连接关闭属于轮次中断，先标记为停止以抑制流异常回调把终态误记为失败。
            sessionContext.stop();
            sessionContext.dispose();
        } catch (Exception e) {
            log.warn("关闭时释放会话资源失败，继续执行清理与补偿", e);
        }
        try {
            cancelPendingApprovals("执行器已关闭");
        } catch (Exception e) {
            log.warn("关闭时取消待批准工具调用失败，继续取消工具调用", e);
        }
        try {
            toolExecutionManager.cancelAll("执行器已关闭，中断了工具调用", channel);
        } catch (Exception e) {
            // 连接已断开时取消通知可能发送失败，不能阻断后面的会话记忆补偿
            log.warn("关闭时取消工具调用失败，继续执行会话记忆补偿", e);
        } finally {
            try {
                toolExecutionManager.shutdown();
            } catch (Exception e) {
                log.warn("关闭工具执行器失败", e);
            }
            try {
                compensateDanglingToolCalls();
            } catch (Exception e) {
                log.warn("关闭时会话记忆补偿失败", e);
            } finally {
                recordInterruptedTurn();
                sessionContext.clearSession();
            }
        }
    }

    /**
     * 通道关闭回调，委托给 {@link #close()}。
     */
    private void onChannelClosed() {
        log.debug("消息通道已关闭，取消所有进行中的 AI 操作");
        close();
    }

    /**
     * 根据 {@link UserRequest#getType()} 将请求分发到对应的处理器，捕获所有未处理异常并下发错误信息。
     *
     * @param request 来自客户端的用户请求
     */
    private void dispatch(UserRequest request) {
        try {
            if (request.getType() == null) {
                channel.sendError("消息类型不能为空");
                return;
            }
            switch (request.getType()) {
                case START_SESSION -> handleStartSession(request);
                case CHAT -> handleChat(request);
                case TOOL_ACK -> handleToolAck(request);
                case STOP -> handleStop();
                case REGISTER_TOOL -> handleRegisterTool(request);
                case APPROVE -> handleApprove(request);
                case SWITCH_MODE -> handleSwitchMode(request);
                default -> channel.sendError("未知消息类型: " + request.getType());
            }
        } catch (Throwable e) {
            channel.sendError("处理消息时发生错误: " + e.getMessage());
            log.error("处理 AI 消息时发生错误", e);
        }
    }

    /**
     * 处理 START_SESSION 请求：解析会话 ID（缺失则生成 UUID），查询会话目录 {@link AiConversation}：
     * <ul>
     *   <li>目录记录已存在：校验当前连接是否为会话 owner（WS 仅 owner：本人；匿名会话仅匿名连接），
     *       无权时抛出 {@link SfcJsonException}，不创建记录也不下发 ACK；</li>
     *   <li>目录记录不存在：以默认标题“新对话”创建目录记录（uid 取当前连接用户，updateAt 取当前时间），
     *       并标记为新会话以触发首次标题生成；</li>
     * </ul>
     * 校验/创建通过后在 {@link SessionContext} 中开启会话并下发 {@link LlmMessageType#SESSION_ACK}。
     * 消息记忆本身仍由 Spring AI Session 在首次 CHAT 时按需创建（带 owner 等 metadata）。
     *
     * @param request 包含 {@link StartSessionPayload} 的用户请求
     */
    private void handleStartSession(UserRequest request) {
        StartSessionPayload startPayload = SfcMapperHolder.mapper.convertValue(
                request.getData(), StartSessionPayload.class);
        String sessionId = startPayload.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            sessionId = UUID.randomUUID().toString();
        }

        UserPrincipal user = channel.getUser();
        AiConversation conversation = aiConversationService.findByConversationId(sessionId);
        boolean isNew = conversation == null;
        if (isNew) {
            // 新建目录记录：默认标题“新对话”、uid 取 channel.getUser()、updateAt 置当前时间
            conversation = aiConversationService.ensureConversation(sessionId,
                    user == null ? null : user.getId());
        }
        validateConversationOwner(conversation, user);
        sessionContext.startSession(sessionId, user, isNew);
        cancelPendingApprovals("会话已切换");
        channel.send(LlmMessageType.SESSION_ACK, new SessionAckPayload(sessionId));
    }

    /**
     * 校验当前 WebSocket 连接是否有权进入指定会话目录。
     * <p>
     * <b>WS 仅 owner 口径：</b>owner 非空时只允许其本人（当前连接 uid 相等）；owner 为空
     * （匿名创建的目录记录）时只允许匿名连接（当前 uid 为 null）。管理员可通过既有 REST 历史接口
     * {@code /api/ai/conversation/messages} 读取他人会话（该接口管理员权限不变），但 WebSocket
     * 入口不做 admin 放行——WS 消息线程无法可靠取得 admin 标记，且不据此放行会话写入。
     * 无权时抛出 {@link SfcJsonException}（错误码 {@link SfcCommonError#SYSTEM_FORBIDDEN}）。
     *
     * @param conversation 已存在的会话目录记录
     * @param user         当前 WebSocket 连接的用户；匿名时为 null
     * @throws SfcJsonException 当前用户无权访问该会话时抛出
     */
    private void validateConversationOwner(AiConversation conversation, UserPrincipal user) {
        Long ownerUid = conversation.getUid();
        Long currentUid = user == null ? null : user.getId();
        // WS 仅 owner：两者都为 null（匿名目录 + 匿名连接）或 uid 相等才放行
        boolean allowed = Objects.equals(ownerUid, currentUid);
        if (!allowed) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
    }

    /**
     * 处理 CHAT 请求：校验会话与 payload，委托 {@link ChatRunner#run} 执行一次 LLM 调用全流程。
     * <p>
     * {@link ChatRunner} 在内部抛出的 {@link SfcJsonException}（来自 {@link LlmResolver} 解析失败）
     * 由本方法捕获并经 {@link MessageChannel#sendError(String)} 下发，不再上抛至
     * {@link #dispatch} 的 {@code catch (Throwable)}。
     *
     * @param request 包含 {@link ChatPayload} 的用户请求
     */
    private void handleChat(UserRequest request) {
        if (!sessionContext.hasSession()) {
            channel.sendError("请先发送 START_SESSION 消息开启会话");
            return;
        }
        ChatPayload chatData = SfcMapperHolder.mapper.convertValue(request.getData(), ChatPayload.class);
        boolean noContent = chatData.getContent() == null;
        boolean noAttachments = chatData.getAttachments() == null || chatData.getAttachments().isEmpty();
        if (chatData.getModelId() == null || (noContent && noAttachments)) {
            channel.sendError("CHAT 消息缺少 modelId，或正文与附件同时为空");
            return;
        }
        try {
            chatRunner.run(chatData, channel, sessionContext,
                    toolExecutionManager, registeredTools, config, pendingOperations);
        } catch (SfcJsonException e) {
            channel.sendError(e.getMessage());
        }
    }

    /**
     * 处理 REGISTER_TOOL 请求：将客户端提供的工具元信息注册为 channel 中介工具回调，
     * 存入 {@link #registeredTools} 并下发 {@link LlmMessageType#REGISTER_TOOL_ACK}。
     *
     * @param request 包含 {@link RegisterToolPayload} 的用户请求
     */
    private void handleRegisterTool(UserRequest request) {
        RegisterToolPayload payload = SfcMapperHolder.mapper.convertValue(
                request.getData(), RegisterToolPayload.class);
        registeredTools.put(payload.getName(),
                toolExecutionManager.createChannelMediatedTool(
                        new RegisteredTool(payload.getName(), payload.getDescription(), payload.getParameters()),
                        channel));
        // 客户端注册敏感工具
        if (payload.isSensitive() && payload.getPurposeTemplate() != null) {
            sensitiveToolRegistry.register(payload.getName(), payload.getPurposeTemplate());
            log.debug("注册客户端敏感工具: {} -> {}", payload.getName(), payload.getPurposeTemplate());
        }
        log.debug("通过 MessageChannel 注册工具: {}", payload.getName());
        channel.send(LlmMessageType.REGISTER_TOOL_ACK, payload.getName());
    }

    /**
     * 处理 TOOL_ACK 请求：将客户端返回的工具执行结果通过
     * {@link ToolExecutionManager#acknowledge(String, String)} 完成待 ACK 的客户端中介工具调用。
     *
     * @param request 包含 {@link ToolCallAckPayload} 的用户请求
     */
    private void handleToolAck(UserRequest request) {
        ToolCallAckPayload ack = SfcMapperHolder.mapper.convertValue(
                request.getData(), ToolCallAckPayload.class);
        if (!toolExecutionManager.acknowledge(ack.getId(), ack.getResult())) {
            log.warn("收到未知工具调用 ID 的 TOOL_ACK: {}", ack.getId());
        }
    }

    /**
     * 处理用户主动中断请求。
     * <p>
     * 依次：
     * <ol>
     *   <li>通过 {@link SessionContext#stop()} 标记停止状态</li>
     *   <li>通过 {@link SessionContext#dispose()} 释放响应流与异步任务（先断开订阅，阻止工具取消后的
     *       错误结果被下一轮工具循环写入会话日志）</li>
     *   <li>通过 {@link ToolExecutionManager#cancelAll(String, MessageChannel)} 取消所有进行中的工具调用</li>
     *   <li>通过 {@link #compensateDanglingToolCalls()} 为会话日志中悬空的工具调用写入中文补偿结果</li>
     *   <li>通过 {@link SessionContext#claimTerminal} 领取唯一终态，记录历史并发送一次
     *       {@link LlmMessageType#DONE} "已停止"</li>
     * </ol>
     */
    private void handleStop() {
        sessionContext.stop();
        // 先取消响应流订阅，再解除工具/审批阻塞：避免工具被取消后 ToolCallingAdvisor 的下一轮
        // 抢先把“取消异常”写成工具结果，从而让补偿器失去写入中文占位的机会。
        try {
            sessionContext.dispose();
        } catch (Exception e) {
            log.warn("停止时释放会话资源失败，继续取消工具调用与补偿", e);
        }
        try {
            cancelPendingApprovals("用户中断了工具调用");
        } catch (Exception e) {
            log.warn("停止时取消待批准工具调用失败，继续取消工具调用", e);
        }
        try {
            toolExecutionManager.cancelAll("用户中断了工具调用", channel);
        } catch (Exception e) {
            log.warn("停止时取消工具调用失败，继续执行会话记忆补偿", e);
        } finally {
            compensateDanglingToolCalls();
        }

        AiTurnTerminal terminal = sessionContext.claimTerminal(AiTurnStatus.STOPPED, "已停止");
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
    }

    /**
     * 处理 SWITCH_MODE 请求：切换当前 AI 会话的授权模式。
     * <p>
     * 切换确认通过独立的 {@link LlmMessageType#MODE_SWITCHED} 消息类型下发，
     * 避免与 LLM 流式回复共用的 {@link LlmMessageType#TEXT} 混淆，导致前端
     * 将系统提示合并进 LLM 消息气泡。
     *
     * @param request 包含 {@link SwitchModePayload} 的用户请求
     */
    private void handleSwitchMode(UserRequest request) {
        SwitchModePayload payload = SfcMapperHolder.mapper.convertValue(
                request.getData(), SwitchModePayload.class);
        boolean fullAuth = "FULL".equalsIgnoreCase(payload.getMode());
        config.setFullAuthMode(fullAuth);
        log.debug("授权模式切换为: {}", fullAuth ? "完全授权" : "普通授权");
        TextPayload textPayload = new TextPayload();
        textPayload.setContent("授权模式已切换为: " + (fullAuth ? "完全授权" : "普通授权"));
        channel.send(LlmMessageType.MODE_SWITCHED, textPayload);
    }

    /**
     * 处理 APPROVE 请求：批准或拒绝敏感工具调用。
     * <p>
     * 仅负责完成 {@link PendingApproval} 的决策句柄解除阻塞等待中的工具调用线程，
     * 工具的最终执行与 {@link LlmMessageType#TOOL_CALL_END} 通知由
     * {@link ToolExecutionManager#executeToolCall} 中的阻塞线程负责。
     *
     * @param request 包含 {@link ApprovePayload} 的用户请求
     */
    private void handleApprove(UserRequest request) {
        ApprovePayload payload = SfcMapperHolder.mapper.convertValue(
                request.getData(), ApprovePayload.class);
        PendingApproval pending = null;
        synchronized (pendingOperations) {
            for (PendingApproval p : pendingOperations) {
                if (p.getToolCallId().equals(payload.getToolCallId())) {
                    pending = p;
                    break;
                }
            }
            if (pending != null) {
                pendingOperations.remove(pending);
            }
        }
        if (pending == null) {
            channel.sendError("未找到待批准的工具调用: " + payload.getToolCallId());
            return;
        }
        pending.complete(payload.isApproved());
    }

    /**
     * 取消所有待批准的敏感工具调用，解除阻塞中的调用线程。
     * <p>
     * 用于用户中断（STOP）、连接关闭、会话切换等场景，避免工具调用线程无限阻塞。
     *
     * @param reason 取消原因
     */
    private void cancelPendingApprovals(String reason) {
        synchronized (pendingOperations) {
            var it = pendingOperations.iterator();
            while (it.hasNext()) {
                it.next().cancel();
                it.remove();
            }
        }
        log.debug("已取消待批准的敏感工具调用: {}", reason);
    }

    /**
     * 补偿会话日志中悬空的工具调用记录。委托给
     * {@link SessionToolCallCompensator#compensate(String)}（基于 Spring AI Session）。
     * 会话不存在或无悬空调用时无操作。
     */
    private void compensateDanglingToolCalls() {
        if (!sessionContext.hasSession()) {
            return;
        }
        compensator.compensate(sessionContext.getConversationId());
    }

    /**
     * 在连接关闭时把尚未结束的当前轮次记录为中断。
     *
     * <p>已经正常完成、失败或停止的轮次已领取过终态，此处不会重复写入。
     */
    private void recordInterruptedTurn() {
        AiTurnTerminal terminal = sessionContext.claimTerminal(
                AiTurnStatus.INTERRUPTED, "连接已断开");
        if (terminal != null) {
            turnRecordService.recordFinished(sessionContext.getConversationId(), terminal);
        }
    }
}

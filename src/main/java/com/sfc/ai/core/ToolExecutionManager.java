package com.sfc.ai.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.sfc.ai.constant.LlmMessageType;
import com.sfc.ai.constant.SensitiveToolCallStatus;
import com.sfc.ai.core.channel.MessageChannel;
import com.sfc.ai.core.tool.ChannelMediatedToolCallback;
import com.sfc.ai.core.tool.PendingApproval;
import com.sfc.ai.core.tool.RegisteredTool;
import com.sfc.ai.core.tool.SfcToolMetadata;
import com.sfc.ai.core.tool.ToolCallExecutionResult;
import com.sfc.ai.core.tool.ToolExecution;
import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.chat.payload.PermissionRequestPayload;
import com.sfc.ai.model.chat.payload.ToolCallEndPayload;
import com.sfc.ai.model.chat.payload.ToolCallStatus;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.media.MediaToolResult;
import com.sfc.ai.model.po.SensitiveToolCallRecord;
import com.sfc.ai.service.SensitiveToolCallRecordService;
import com.sfc.common.model.UserPrincipal;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 工具调用执行管理器。
 * <p>
 * 集中管理以下职责：
 * <ul>
 *   <li>已发送 {@link LlmMessageType#TOOL_CALL_START} 但尚未完成的工具调用注册表
 *       （{@link #announcedToolCalls}，id → toolName），涵盖<b>已通知但尚未执行</b>与
 *       <b>正在执行中</b>两种状态</li>
 *   <li>正在执行中的内建工具调用注册表（{@link #runningToolCalls}，id → {@link ToolExecution}），
 *       是 {@link #announcedToolCalls} 的子集，用于持有可中断的 Future 句柄</li>
 *   <li>待 ACK 的客户端中介工具调用注册表（{@link #pendingToolCalls}）</li>
 *   <li>内建工具虚拟线程执行器</li>
 *   <li>工具取消与确认</li>
 *   <li>单次工具调用执行（{@link #executeToolCall}）：身份上下文绑定（{@link SfcCurrentUserSupport}）、可中断执行、
 *       {@link LlmMessageType#TOOL_CALL_END} 生命周期通知</li>
 * </ul>
 * <p>
 * 通过 {@link #announcedToolCalls} 的原子 remove 仲裁谁负责发送
 * {@link LlmMessageType#TOOL_CALL_END}，避免重复发送：
 * <ul>
 *   <li>正常完成 / 工具异常 → {@link #executeToolCall} 负责发送（SUCCESS / ERROR）</li>
 *   <li>用户 STOP / 连接关闭中断 → {@link #cancelRunningTools} 负责发送（CANCELLED），
 *       覆盖<b>已通知但尚未执行</b>与<b>正在执行中</b>的全部工具调用</li>
 * </ul>
 */
@Slf4j
public class ToolExecutionManager {

    /**
     * 已发送 {@link LlmMessageType#TOOL_CALL_START} 但尚未完成的工具调用注册表。
     * <p>
     * key 为工具调用 ID，value 为工具名称。涵盖已通知但尚未执行与正在执行中两种状态，
     * 是 STOP / 连接关闭时发送 {@link LlmMessageType#TOOL_CALL_END}(CANCELLED) 的完整集合。
     */
    private final ConcurrentHashMap<String, String> announcedToolCalls = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, ToolExecution> runningToolCalls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<String>> pendingToolCalls = new ConcurrentHashMap<>();
    private final ExecutorService toolExecutor = Executors.newVirtualThreadPerTaskExecutor();

    /** 默认允许通过 WebSocket 直接下发的工具参数/结果最大字符数 */
    public static final int DEFAULT_MAX_TOOL_PAYLOAD_LENGTH = 4096;

    /** 敏感工具调用记录服务 */
    private final SensitiveToolCallRecordService recordService;

    /** WebSocket 下发工具调用消息时允许携带的参数与结果最大字符数 */
    private final int maxToolPayloadLength;

    /**
     * 构造工具执行管理器（使用默认长度阈值 {@link #DEFAULT_MAX_TOOL_PAYLOAD_LENGTH}）。
     *
     * @param recordService 敏感工具调用记录服务，用于记录 LLM 发起的敏感工具调用
     */
    public ToolExecutionManager(SensitiveToolCallRecordService recordService) {
        this(recordService, DEFAULT_MAX_TOOL_PAYLOAD_LENGTH);
    }

    /**
     * 构造工具执行管理器。
     *
     * @param recordService        敏感工具调用记录服务，用于记录 LLM 发起的敏感工具调用
     * @param maxToolPayloadLength 允许通过 WebSocket 直接下发的工具参数/结果最大字符数（小于等于 0 时回退默认值）
     */
    public ToolExecutionManager(SensitiveToolCallRecordService recordService, int maxToolPayloadLength) {
        this.recordService = recordService;
        this.maxToolPayloadLength = maxToolPayloadLength > 0 ? maxToolPayloadLength : DEFAULT_MAX_TOOL_PAYLOAD_LENGTH;
    }

    /**
     * 获取当前配置的 WebSocket 工具参数/结果最大字符数阈值。
     *
     * @return 最大字符数阈值
     */
    public int getMaxToolPayloadLength() {
        return maxToolPayloadLength;
    }

    /**
     * 声明一个即将开始的工具调用。
     * <p>
     * 在发送 {@link LlmMessageType#TOOL_CALL_START} 之后、实际执行工具之前调用，
     * 将工具调用 ID 注册到 {@link #announcedToolCalls}，确保 STOP 中断时即使该工具
     * 尚未进入执行也能收到 {@link LlmMessageType#TOOL_CALL_END}(CANCELLED) 通知。
     *
     * @param toolCallId 工具调用 ID，与 {@link LlmMessageType#TOOL_CALL_START} 一致
     * @param toolName   工具名称
     */
    public void announceToolCall(String toolCallId, String toolName) {
        announcedToolCalls.put(toolCallId, toolName);
    }

    /**
     * 执行单次内建工具调用。
     * <p>
     * 将工具调用提交到独立的虚拟线程执行器执行，使其可被 {@link Thread#interrupt()} 硬中断，
     * 避免直接在 Reactor 共享线程上阻塞或被中断而污染线程池。
     * 执行完成后立即发送 {@link LlmMessageType#TOOL_CALL_END}(SUCCESS / ERROR)。
     * <p>
     * 通过 {@link #announcedToolCalls} 原子 remove 仲裁是否由本方法发送 END：
     * <ul>
     *   <li>成功 / 异常 → remove 返回非 null，本方法发送 END</li>
     *   <li>STOP 中断取消 → remove 返回 null（已被 {@link #cancelRunningTools} 移除并发送 CANCELLED），
     *       本方法不发送 END</li>
     * </ul>
     * <p>
     * 入口处检查 {@link #announcedToolCalls} 是否仍包含本工具调用 ID，若已被
     * {@link #cancelRunningTools} 移除则说明已发送 CANCELLED，本方法直接返回中断结果字符串，
     * 不再提交执行器执行，避免 STOP 后继续执行未开始的工具。
     *
     * @param callback    被调用的工具回调（未装饰的原始回调）
     * @param toolCallId  工具调用 ID，与 {@link LlmMessageType#TOOL_CALL_START} 一致
     * @param toolName    工具名称
     * @param toolInput   工具输入参数（JSON 字符串）
     * @param toolContext            工具上下文
     * @param user                   当前用户，用于绑定到工具执行线程的身份上下文
     *                               （{@link SfcCurrentUserSupport#bind(UserPrincipal)}）；可为 null
     * @param channel                消息通道，用于发送 {@link LlmMessageType#TOOL_CALL_END}
     * @param pendingOps             待批准的操作列表
     * @param conversationId         当前 AI 会话 ID，用于调用记录
     * @return 工具结构化执行结果（含文本与可选媒体附件）；若已被 STOP 取消则返回占位中断结果
     */
    public ToolCallExecutionResult executeToolCall(ToolCallback callback, String toolCallId, String toolName,
                                                   String toolInput, ToolContext toolContext,
                                                   UserPrincipal user, MessageChannel channel,
                                                   List<PendingApproval> pendingOps,
                                                   String conversationId) {
        // 入口检查：若 STOP 已移除 announcedToolCalls 并发送 CANCELLED，则不再执行
        if (!announcedToolCalls.containsKey(toolCallId)) {
            log.debug("工具调用已被取消，跳过执行 id: {} name: {}", toolCallId, toolName);
            return ToolCallExecutionResult.textOnly("工具调用已被用户中断取消。");
        }

        // 从回调自带的统一元数据中读取敏感配置与媒体返回标记
        SfcToolMetadata metadata = SfcToolMetadata.from(callback);
        boolean fullAuthMode = Boolean.TRUE.equals(toolContext.getContext().get("fullAuthMode"));
        boolean isSensitive = metadata.isSensitive();
        boolean approvedByUser = false;
        Map<String, Object> arguments = null;
        String purpose = null;
        if (!fullAuthMode && isSensitive) {
            arguments = parseJsonArguments(toolInput);
            purpose = metadata.resolvePurpose(toolName, arguments);
            PendingApproval pending = new PendingApproval(toolCallId, toolName, arguments, purpose, callback, Instant.now(), user);
            pendingOps.add(pending);

            PermissionRequestPayload reqPayload = new PermissionRequestPayload();
            reqPayload.setToolCallId(toolCallId);
            reqPayload.setToolName(toolName);
            reqPayload.setPurpose(purpose);
            reqPayload.setArguments(arguments);
            channel.send(LlmMessageType.PERMISSION_REQUEST, reqPayload);

            // 阻塞等待用户批准/拒绝；连接关闭或用户中断时被取消并返回 null
            Boolean decision = awaitApproval(pending, toolCallId);
            if (decision == null) {
                if (announcedToolCalls.remove(toolCallId) != null) {
                    notifyEnd(channel, toolCallId, toolName, toolInput, null,
                            ToolCallStatus.CANCELLED, "工具调用已被取消", List.of());
                }
                return ToolCallExecutionResult.textOnly("工具调用已被用户中断取消。");
            }
            if (!decision) {
                if (announcedToolCalls.remove(toolCallId) != null) {
                    notifyEnd(channel, toolCallId, toolName, toolInput, null,
                            ToolCallStatus.CANCELLED, "用户拒绝了操作", List.of());
                }
                recordSensitiveCall(user, conversationId, toolName, arguments, purpose,
                        SensitiveToolCallStatus.REJECTED, false, null);
                return ToolCallExecutionResult.textOnly("用户拒绝了该操作，请勿执行。");
            }
            approvedByUser = true;
        } else if (isSensitive) {
            arguments = parseJsonArguments(toolInput);
            purpose = metadata.resolvePurpose(toolName, arguments);
        }

        Future<ToolCallExecutionResult> future = toolExecutor.submit(() -> {
            String rawResult;
            try {
                if (user != null) {
                    // 工具执行在独立虚拟线程上，请求上下文已丢失：显式把身份绑定到本线程
                    SfcCurrentUserSupport.bind(user);
                }
                rawResult = callback.call(toolInput, toolContext);
            } finally {
                if (user != null) {
                    SfcCurrentUserSupport.unbind();
                }
            }
            return unpackToolResult(callback, metadata, toolName, rawResult);
        });
        runningToolCalls.put(toolCallId, new ToolExecution(future, toolCallId, toolName));

        try {
            ToolCallExecutionResult executionResult = future.get();
            if (announcedToolCalls.remove(toolCallId) != null) {
                runningToolCalls.remove(toolCallId);
                notifyEnd(channel, toolCallId, toolName, toolInput, executionResult.text(),
                        ToolCallStatus.SUCCESS, null, executionResult.attachments());
                if (isSensitive) {
                    recordSensitiveCall(user, conversationId, toolName, arguments, purpose,
                            approvedByUser ? SensitiveToolCallStatus.APPROVED_EXECUTED : SensitiveToolCallStatus.AUTO_EXECUTED,
                            true, executionResult.text());
                }
            }
            return executionResult;
        } catch (CancellationException e) {
            announcedToolCalls.remove(toolCallId);
            runningToolCalls.remove(toolCallId);
            log.debug("工具调用被中断取消 id: {} name: {}", toolCallId, toolName);
            throw new ToolExecutionException(callback.getToolDefinition(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            announcedToolCalls.remove(toolCallId);
            runningToolCalls.remove(toolCallId);
            log.debug("工具调用等待被中断 id: {} name: {}", toolCallId, toolName);
            throw new ToolExecutionException(callback.getToolDefinition(), e);
        } catch (ExecutionException e) {
            if (announcedToolCalls.remove(toolCallId) != null) {
                runningToolCalls.remove(toolCallId);
                Throwable cause = e.getCause();
                String errorMessage = cause != null ? cause.getMessage() : e.getMessage();
                notifyEnd(channel, toolCallId, toolName, toolInput, null,
                        ToolCallStatus.ERROR, errorMessage, List.of());
                if (isSensitive) {
                    recordSensitiveCall(user, conversationId, toolName, arguments, purpose,
                            approvedByUser ? SensitiveToolCallStatus.APPROVED_EXECUTED : SensitiveToolCallStatus.AUTO_EXECUTED,
                            false, errorMessage);
                }
            }
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            if (cause instanceof Exception ex) {
                throw new ToolExecutionException(callback.getToolDefinition(), ex);
            }
            throw new RuntimeException(e);
        }
    }

    /**
     * 创建一个客户端中介工具回调，将工具执行委托给前端客户端。
     *
     * @param tool    注册的工具元信息
     * @param channel 消息通道，用于发送 TOOL_CALL_REQ
     * @return 客户端中介工具回调
     */
    public ToolCallback createChannelMediatedTool(RegisteredTool tool, MessageChannel channel) {
        return new ChannelMediatedToolCallback(tool, channel, pendingToolCalls);
    }

    /**
     * 确认（ACK）一个客户端中介工具调用的结果。
     *
     * @param callId 工具调用 ID
     * @param result 工具执行结果
     * @return true 如果找到并完成对应的 Future，false 表示未知 ID
     */
    public boolean acknowledge(String callId, String result) {
        CompletableFuture<String> future = pendingToolCalls.remove(callId);
        if (future != null) {
            future.complete(result);
            return true;
        }
        return false;
    }

    /**
     * 取消所有已发送 {@link LlmMessageType#TOOL_CALL_START} 但尚未完成的工具调用，
     * 对每个成功仲裁的调用发送 {@link LlmMessageType#TOOL_CALL_END}(CANCELLED)。
     * <p>
     * 遍历 {@link #announcedToolCalls}（而非仅 {@link #runningToolCalls}），覆盖：
     * <ul>
     *   <li>正在执行中的工具：取消其 Future 并发送 CANCELLED</li>
     *   <li>已通知但尚未进入执行的工具：直接发送 CANCELLED（无 Future 需取消）</li>
     * </ul>
     * 通过 {@link #announcedToolCalls} 原子 remove 仲裁：
     * <ul>
     *   <li>remove 返回非 null → 由本方法发送 CANCELLED</li>
     *   <li>remove 返回 null → {@link #executeToolCall} 已完成并发送 END，不重复发送</li>
     * </ul>
     *
     * @param reason  取消原因（如 "用户中断了工具调用"）
     * @param channel 消息通道，用于发送取消通知
     */
    public void cancelRunningTools(String reason, MessageChannel channel) {
        announcedToolCalls.forEach((toolCallId, toolName) -> {
            if (announcedToolCalls.remove(toolCallId) != null) {
                ToolExecution exec = runningToolCalls.remove(toolCallId);
                if (exec != null) {
                    exec.future().cancel(true);
                }
                try {
                    sendCancelled(toolCallId, toolName, reason, channel);
                } catch (Exception e) {
                    // 取消通知发送失败（连接已关闭等）不能中断其余工具调用的取消，
                    // 也不能阻断 AgentExecutor.close() 中的会话记忆补偿。
                    log.warn("发送工具调用取消通知失败 id: {} name: {}", toolCallId, toolName, e);
                }
            }
        });
        runningToolCalls.clear();
    }

    /**
     * 取消所有待 ACK 的客户端中介工具调用。
     */
    public void cancelPendingTools() {
        pendingToolCalls.values().forEach(f -> f.cancel(true));
        pendingToolCalls.clear();
    }

    /**
     * 取消所有工具调用（内建 + 客户端中介）。
     *
     * @param reason  取消原因
     * @param channel 消息通道
     */
    public void cancelAll(String reason, MessageChannel channel) {
        cancelRunningTools(reason, channel);
        cancelPendingTools();
    }

    /**
     * 关闭虚拟线程执行器。
     */
    public void shutdown() {
        toolExecutor.shutdownNow();
    }

    private void notifyEnd(MessageChannel channel, String toolCallId, String toolName,
                           String toolInput, String result, ToolCallStatus status, String errorMessage,
                           List<MediaAttachmentVo> attachments) {
        ToolCallEndPayload payload = new ToolCallEndPayload();
        payload.setId(toolCallId);
        payload.setName(toolName);
        int argsLength = toolInput != null ? toolInput.length() : 0;
        int resultLength = result != null ? result.length() : 0;
        if (result != null && argsLength + resultLength > maxToolPayloadLength) {
            // 参数与结果总长度超出 WebSocket 安全阈值时置空 result 并打标记，避免触发单帧大小上限
            payload.setResult(null);
            payload.setResultTooLarge(true);
            log.debug("工具调用参数与结果总长过大已省略结果下发 id: {} name: {} argsLen: {} resultLen: {} limit: {}",
                    toolCallId, toolName, argsLength, resultLength, maxToolPayloadLength);
        } else {
            payload.setResult(result);
            payload.setResultTooLarge(false);
        }
        payload.setStatus(status);
        payload.setErrorMessage(errorMessage);
        payload.setAttachments(attachments);
        channel.send(LlmMessageType.TOOL_CALL_END, payload);
        log.debug("工具调用完成 id: {} name: {} status: {}", toolCallId, toolName, status);
    }

    private static void sendCancelled(String toolCallId, String toolName, String reason, MessageChannel channel) {
        ToolCallEndPayload payload = new ToolCallEndPayload();
        payload.setId(toolCallId);
        payload.setName(toolName);
        payload.setStatus(ToolCallStatus.CANCELLED);
        payload.setErrorMessage(reason);
        channel.send(LlmMessageType.TOOL_CALL_END, payload);
    }

    /**
     * 阻塞等待用户对敏感工具调用的批准决策。
     *
     * @param pending    待批准的敏感工具调用记录
     * @param toolCallId 工具调用 ID
     * @return true 批准，false 拒绝，null 取消（连接关闭/用户中断/线程被中断）
     */
    private static Boolean awaitApproval(PendingApproval pending, String toolCallId) {
        try {
            return pending.awaitDecision();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pending.cancel();
            log.debug("等待批准被中断 id: {}", toolCallId);
            return null;
        }
    }

    /**
     * 记录一次敏感工具调用。
     * <p>
     * 落库失败仅记录告警日志，不影响工具调用主流程。
     *
     * @param user           发起调用的用户，可为 null
     * @param conversationId 当前 AI 会话 ID
     * @param toolName       敏感工具名称
     * @param arguments      工具调用参数
     * @param purpose        工具用途说明
     * @param status         调用状态（自动执行 / 批准执行 / 拒绝）
     * @param success        是否执行成功
     * @param result         工具执行结果或错误信息
     */
    private void recordSensitiveCall(UserPrincipal user, String conversationId, String toolName,
                                     Map<String, Object> arguments, String purpose,
                                     SensitiveToolCallStatus status, boolean success, String result) {
        try {
            SensitiveToolCallRecord record = new SensitiveToolCallRecord();
            if (user != null) {
                record.setUid(user.getId());
                record.setUsername(user.getUsername());
            }
            record.setConversationId(conversationId);
            record.setToolName(toolName);
            record.setPurpose(purpose);
            record.setArguments(SfcMapperHolder.toJsonNoEx(arguments));
            record.setStatus(status);
            record.setSuccess(success);
            record.setResult(result);
            recordService.save(record);
        } catch (Exception e) {
            log.warn("记录敏感工具调用失败 tool: {} status: {}", toolName, status, e);
        }
    }

    /**
     * 将原始工具回调字符串拆包为结构化执行结果。
     * <p>
     * 仅对元数据中标记 {@link SfcToolMetadata#isReturnsMediaResult()} 为 {@code true} 的内建媒体工具
     * 将返回值反序列化为 {@link MediaToolResult}，拆出纯文本说明与媒体附件列表；普通工具、MCP 工具与
     * 客户端注册工具原样按纯文本返回，杜绝外部响应伪造附件。
     *
     * @param callback  实际执行的工具回调
     * @param metadata  工具统一元数据
     * @param toolName  工具名称
     * @param rawResult 工具回调返回的原始字符串
     * @return 结构化执行结果
     */
    private static ToolCallExecutionResult unpackToolResult(ToolCallback callback, SfcToolMetadata metadata,
                                                            String toolName, String rawResult) {
        if (!metadata.isReturnsMediaResult()) {
            return ToolCallExecutionResult.textOnly(rawResult);
        }
        if (!SfcStringUtils.hasText(rawResult)) {
            throw new ToolExecutionException(callback.getToolDefinition(),
                    new IllegalStateException("媒体工具返回结果为空: " + toolName));
        }
        try {
            MediaToolResult mediaResult = SfcMapperHolder.mapper.readValue(rawResult, MediaToolResult.class);
            if (mediaResult == null) {
                return ToolCallExecutionResult.textOnly("");
            }
            return ToolCallExecutionResult.of(mediaResult.getMessage(), mediaResult.getAttachments());
        } catch (Exception e) {
            throw new ToolExecutionException(callback.getToolDefinition(),
                    new IllegalStateException("解析媒体工具返回结果失败: " + toolName, e));
        }
    }

    private static Map<String, Object> parseJsonArguments(String toolInput) {
        try {
            return SfcMapperHolder.mapper.readValue(toolInput,
                    new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("解析工具参数 JSON 失败: {}", e.getMessage());
            return Map.of();
        }
    }
}

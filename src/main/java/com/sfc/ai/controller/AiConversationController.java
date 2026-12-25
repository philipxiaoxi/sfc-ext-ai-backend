package com.sfc.ai.controller;

import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.po.AiConversation;
import com.sfc.ai.model.vo.ConversationHistoryVo;
import com.sfc.ai.model.vo.ToolCallDetailVo;
import com.sfc.ai.service.AiConversationService;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * AI 对话管理控制器。
 */
@RestController
@RequestMapping("/api/ai/conversation")
public class AiConversationController {

    @Autowired
    private AiConversationService aiConversationService;

    /**
     * 获取当前用户的对话列表，按更新时间降序排列。
     */
    @GetMapping("list")
    public SfcJsonResult<List<AiConversation>> list() {
        Long uid = SfcCurrentUserSupport.getCurrentUid();
        return SfcJsonResult.getInstance(aiConversationService.findByUidOrderByUpdateAtDesc(uid));
    }

    /**
     * 获取指定会话的完整历史消息记录。
     * <p>
     * 返回的 {@link ConversationHistoryVo#getMessages()} 包含用户消息、AI 助手思考内容与正文、
     * 工具调用及其结果，以及用于恢复轮次终态和耗时的附加 {@code done} 记录，前端可直接渲染。
     *
     * @param conversationId 会话 ID（对应 WebSocket 协议的 sessionId）
     * @return 会话历史 VO
     */
    @GetMapping("messages")
    public SfcJsonResult<ConversationHistoryVo> getMessages(@RequestParam String conversationId) {
        AiConversation conversation = aiConversationService.findByConversationId(conversationId);
        if (conversation == null) {
            throw new SfcJsonException("会话不存在");
        }
        validateConversationReadAccess(conversation);
        return SfcJsonResult.getInstance(aiConversationService.getConversationMessages(conversationId));
    }

    /**
     * 按会话 ID 与工具调用 ID 查询单次工具调用的完整详情（输入参数与执行结果）。
     * <p>
     * 当 WebSocket 下发的 {@code TOOL_CALL_START} 或 {@code TOOL_CALL_END} 因体积过大而省略
     * {@code arguments} 或 {@code result} 字段时，前端可通过本接口按需拉取完整内容。
     *
     * @param conversationId 会话 ID（对应 WebSocket 协议的 sessionId）
     * @param toolCallId     工具调用 ID
     * @return 工具调用完整详情 VO
     */
    @GetMapping("toolDetail")
    public SfcJsonResult<ToolCallDetailVo> getToolDetail(@RequestParam String conversationId,
                                                         @RequestParam String toolCallId) {
        AiConversation conversation = aiConversationService.findByConversationId(conversationId);
        if (conversation == null) {
            throw new SfcJsonException("会话不存在");
        }
        validateConversationReadAccess(conversation);
        return SfcJsonResult.getInstance(aiConversationService.getToolCallDetail(conversationId, toolCallId));
    }

    /**
     * 校验当前 HTTP 请求是否有权读取指定会话的历史消息。
     * <p>
     * owner 非空时沿用既有口径：本人或管理员可读（{@link SfcUIDValidator#validateWithException(long, boolean)}）。
     * owner 为空（匿名会话）时，仅匿名请求（当前 uid 为 null）或管理员可读；其他已登录用户无权读取。
     * 显式判空避免把 null owner 直接传给 primitive long 参数导致拆箱 NPE。
     *
     * @param conversation 会话目录记录
     * @throws SfcJsonException 当前请求无权读取该会话时抛出（错误码 {@link SfcCommonError#SYSTEM_FORBIDDEN}）
     */
    private void validateConversationReadAccess(AiConversation conversation) {
        Long ownerUid = conversation.getUid();
        if (ownerUid != null) {
            SfcUIDValidator.validateWithException(ownerUid, true);
            return;
        }
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid != null && !SfcCurrentUserSupport.currentIsAdmin()) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
    }
}

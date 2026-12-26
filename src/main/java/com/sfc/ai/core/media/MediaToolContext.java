package com.sfc.ai.core.media;

import com.sfc.common.model.UserPrincipal;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 传给媒体读图工具的单轮上下文。
 */
@Getter
@RequiredArgsConstructor
public class MediaToolContext {

    /** 工具上下文中保存该对象的键。 */
    public static final String TOOL_CONTEXT_KEY = "sfc.ai.mediaToolContext";

    /** 当前 AI 会话 ID。 */
    private final String conversationId;

    /** 当前登录用户。 */
    private final UserPrincipal user;

    /** 当前轮次共享的媒体限额。 */
    private final MediaTurnBudget budget;
}

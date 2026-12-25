package com.sfc.ai.core;

import lombok.Data;

/**
 * Agent 执行器配置。
 */
@Data
public class AgentExecutorConfig {
    /**
     * 是否自动根据首条消息生成对话标题，默认 true
     */
    private boolean autoGenerateTitle = true;

    /**
     * 是否完全授权模式，开启后敏感工具直接执行无需用户批准。
     */
    private boolean fullAuthMode;

    /**
     * WebSocket 单次工具调用消息中允许携带的参数与结果最大字符数（默认 4096）。
     * START 时仅按参数长度判断；END 时按参数长度与结果长度之和判断，超出则置空并打标记。
     */
    private int maxToolPayloadLength = 4096;
}

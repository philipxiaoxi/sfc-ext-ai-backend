package com.sfc.ai.model.vo;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/**
 * MCP 服务连接测试响应 VO。
 */
@Data
public class McpTestResultVo {

    /**
     * 是否连接并握手成功
     */
    private boolean success;

    /**
     * 成功或失败说明信息
     */
    private String message;

    /**
     * 握手与拉取工具列表总耗时（毫秒）
     */
    private long durationMs;

    /**
     * 远端 MCP 服务端声明的名称
     */
    private String serverName;

    /**
     * 远端 MCP 服务端声明的版本
     */
    private String serverVersion;

    /**
     * 协商后的 MCP 协议版本
     */
    private String protocolVersion;

    /**
     * 从服务端发现的工具清单
     */
    private List<McpToolInfoVo> tools = Collections.emptyList();
}

package com.sfc.ai.constant;

/**
 * MCP（Model Context Protocol）客户端传输协议类型。
 */
public enum McpTransportType {

    /**
     * Streamable HTTP 传输协议（MCP 新版标准 HTTP 传输）
     */
    STREAMABLE_HTTP,

    /**
     * SSE（Server-Sent Events）传统 HTTP 传输协议
     */
    SSE,

    /**
     * 标准输入输出子进程传输协议（仅管理员可配置）
     */
    STDIO
}

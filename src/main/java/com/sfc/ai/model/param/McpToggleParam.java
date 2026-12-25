package com.sfc.ai.model.param;

import lombok.Data;

/**
 * 切换 MCP 服务启用状态的请求参数。
 */
@Data
public class McpToggleParam {

    /**
     * 目标 MCP 服务主键 ID
     */
    private Long mcpServerId;

    /**
     * 目标启用状态（true 启用，false 停用）
     */
    private Boolean enabled;
}

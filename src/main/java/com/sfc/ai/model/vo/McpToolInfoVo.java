package com.sfc.ai.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * MCP 服务端暴露的单个工具摘要信息。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class McpToolInfoVo {

    /**
     * 工具原始名称
     */
    private String name;

    /**
     * 工具功能描述
     */
    private String description;
}

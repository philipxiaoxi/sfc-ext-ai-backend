package com.sfc.ai.core.tool;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 通过 {@code REGISTER_TOOL} 消息注册的客户端动态工具元信息。
 */
@Data
@AllArgsConstructor
public class RegisteredTool {

    /** 工具名称。 */
    private String name;

    /** 工具功能描述。 */
    private String description;

    /** 工具入参 JSON Schema。 */
    private String inputSchema;

    /** 工具统一元数据（含敏感操作审批配置）。 */
    private SfcToolMetadata metadata;
}

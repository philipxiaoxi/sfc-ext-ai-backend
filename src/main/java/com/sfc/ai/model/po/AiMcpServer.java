package com.sfc.ai.model.po;

import com.sfc.ai.constant.McpTransportType;
import com.sfc.cloud.data.model.SfcAuditModel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * AI MCP 服务配置实体。
 * <p>
 * 归属规则与 {@link LlmProvider} 一致：{@code uid = 0} 表示管理员在管理后台配置的公共 MCP 服务
 * （全员可用，仅管理员可写），{@code uid > 0} 表示用户自行配置的个人 MCP 服务（仅本人可用）。
 */
@Getter
@Setter
@Entity
@Table(name = "ai_mcp_server", indexes = {
        @Index(name = "idx_ai_mcp_server_uid", columnList = "uid"),
        @Index(name = "idx_ai_mcp_server_name", columnList = "name")
})
public class AiMcpServer extends SfcAuditModel {

    /**
     * MCP 服务显示名称
     */
    @Column(nullable = false, length = 128)
    private String name;

    /**
     * MCP 服务简要说明（可选）
     */
    @Column(length = 512)
    private String description;

    /**
     * 传输协议类型（STREAMABLE_HTTP / SSE / STDIO）
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private McpTransportType transportType;

    /**
     * 远程 MCP 服务端地址（STREAMABLE_HTTP / SSE 使用）
     */
    @Column(length = 1024)
    private String url;

    /**
     * 自定义请求头（JSON 格式 Map&lt;String, String&gt;，STREAMABLE_HTTP / SSE 使用）
     */
    @Column(columnDefinition = "text")
    private String headers;

    /**
     * STDIO 启动命令（仅管理员 STDIO 类型使用）
     */
    @Column(length = 512)
    private String command;

    /**
     * STDIO 命令参数列表（JSON 格式 List&lt;String&gt;，仅管理员 STDIO 类型使用）
     */
    @Column(columnDefinition = "text")
    private String args;

    /**
     * STDIO 环境变量（JSON 格式 Map&lt;String, String&gt;，仅管理员 STDIO 类型使用）
     */
    @Column(columnDefinition = "text")
    private String env;

    /**
     * 请求超时时间（秒，为空时使用系统默认值）
     */
    private Integer timeoutSeconds;

    /**
     * 启用状态：
     * <ul>
     *   <li>公共 MCP（uid=0）：管理员全局启停开关，关闭后对所有用户不可用</li>
     *   <li>个人 MCP（uid&gt;0）：用户个人启用开关</li>
     * </ul>
     */
    @Column(nullable = false)
    private Boolean enabled = true;

    /**
     * 是否默认对普通用户启用（仅公共 MCP 有效；用户未显式设置个人偏好时生效）
     */
    @Column(nullable = false)
    private Boolean defaultEnabled = false;
}

package com.sfc.ai.model.vo;

import lombok.Data;

/**
 * AI 对话框 MCP 菜单展示项 VO。
 * <p>
 * 仅包含展示与启停所需的最小非敏感字段，确保公共 MCP 的 URL、请求头、命令、环境变量等敏感配置
 * 绝不向普通用户泄露。
 */
@Data
public class McpAvailableItemVo {

    /**
     * MCP 服务主键 ID
     */
    private Long id;

    /**
     * MCP 服务显示名称
     */
    private String name;

    /**
     * MCP 服务简要描述（仅个人 MCP 或无敏感信息的公共说明可展示）
     */
    private String description;

    /**
     * 是否为管理员配置的公共 MCP 服务（公共服务在聊天框中仅支持启停，不可编辑/删除）
     */
    private Boolean isPublic;

    /**
     * 当前用户视角下是否处于启用状态
     */
    private Boolean enabled;
}

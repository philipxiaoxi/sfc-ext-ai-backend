package com.sfc.ai.model.param;

import com.sfc.ai.constant.McpTransportType;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * MCP 服务保存及测试连接的结构化请求参数。
 */
@Data
public class McpServerSaveParam {

    /**
     * 主键 ID（编辑时传入，新增与纯测试可为空）
     */
    private Long id;

    /**
     * 归属用户 ID（0 表示管理后台公共 MCP，仅管理员可传；为空时默认当前登录用户）
     */
    private Long uid;

    /**
     * MCP 服务显示名称
     */
    private String name;

    /**
     * MCP 服务简要描述（可选）
     */
    private String description;

    /**
     * 传输协议类型（STREAMABLE_HTTP / SSE / STDIO）
     */
    private McpTransportType transportType;

    /**
     * 远程 MCP 地址（STREAMABLE_HTTP / SSE 使用）
     */
    private String url;

    /**
     * 自定义请求头键值对（STREAMABLE_HTTP / SSE 使用）
     */
    private Map<String, String> headers;

    /**
     * STDIO 启动命令（仅管理员 STDIO 使用）
     */
    private String command;

    /**
     * STDIO 命令参数列表（仅管理员 STDIO 使用）
     */
    private List<String> args;

    /**
     * STDIO 环境变量键值对（仅管理员 STDIO 使用）
     */
    private Map<String, String> env;

    /**
     * 请求超时时间（秒，可选）
     */
    private Integer timeoutSeconds;

    /**
     * 启用状态（公共 MCP 表示全局启用；个人 MCP 表示个人启用）
     */
    private Boolean enabled;

    /**
     * 是否默认对普通用户启用（仅公共 MCP 生效）
     */
    private Boolean defaultEnabled;
}

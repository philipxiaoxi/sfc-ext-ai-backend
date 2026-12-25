package com.sfc.ai.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 服务 MCP 客户端配置属性。
 */
@Data
@ConfigurationProperties(prefix = "sfc.ai.mcp")
public class AiMcpProperties {

    /**
     * 是否允许普通用户配置指向私网 / 环回 / 链路本地地址的远程 MCP 服务。
     * <p>
     * 管理员配置的公共 MCP 服务不受此限制。默认关闭（false）以防止 SSRF 风险。
     */
    private boolean allowPrivateNetwork = false;

    /**
     * MCP 客户端默认请求与初始化超时时间（秒）。
     */
    private int defaultTimeoutSeconds = 30;

    /**
     * 允许用户配置的最大超时时间（秒）。
     */
    private int maxTimeoutSeconds = 120;

    /**
     * MCP 客户端连接池空闲过期时间（秒），超过该时间未被使用将自动关闭并释放资源。
     */
    private long clientIdleTtlSeconds = 600;

    /**
     * 单个普通用户允许添加的个人 MCP 服务数量上限（小于等于 0 表示不限制）。
     */
    private int maxPersonalServersPerUser = 20;
}

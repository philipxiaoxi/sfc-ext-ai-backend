package com.sfc.ai.service;

import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.cloud.data.service.SfcCrudService;

import java.util.Collection;
import java.util.List;

/**
 * AI MCP 服务配置业务接口。
 */
public interface AiMcpServerService extends SfcCrudService<AiMcpServer> {

    /**
     * 按多个用户 ID 查询 MCP 服务列表。
     *
     * @param uids 用户 ID 集合
     * @return MCP 服务列表
     */
    List<AiMcpServer> findByUidIn(Collection<Long> uids);

    /**
     * 统计指定用户创建的 MCP 服务数量。
     *
     * @param uid 用户 ID
     * @return MCP 服务数量
     */
    long countByUid(Long uid);

    /**
     * 查询指定用户当前所有生效且已启用的 MCP 服务（包含全局启用且用户启用/默认启用的公共 MCP，以及用户个人已启用的 MCP）。
     *
     * @param uid 当前用户 ID（为 null 时仅返回全局启用且默认启用的公共 MCP；未登录调用方一般不启用）
     * @return 按公共在前、个人在后排序的已启用 MCP 服务实体列表
     */
    List<AiMcpServer> findEffectiveEnabledServers(Long uid);
}

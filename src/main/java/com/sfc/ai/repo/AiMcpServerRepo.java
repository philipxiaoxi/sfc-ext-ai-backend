package com.sfc.ai.repo;

import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.cloud.data.repo.SfcBaseRepo;

import java.util.Collection;
import java.util.List;

/**
 * AI MCP 服务配置数据仓库。
 */
public interface AiMcpServerRepo extends SfcBaseRepo<AiMcpServer> {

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
}

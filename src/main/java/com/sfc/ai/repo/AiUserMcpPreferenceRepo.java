package com.sfc.ai.repo;

import com.sfc.ai.model.po.AiUserMcpPreference;
import com.sfc.cloud.data.repo.SfcBaseRepo;

import java.util.List;
import java.util.Optional;

/**
 * 用户 MCP 启用偏好数据仓库。
 */
public interface AiUserMcpPreferenceRepo extends SfcBaseRepo<AiUserMcpPreference> {

    /**
     * 查询指定用户的全部 MCP 偏好记录。
     *
     * @param uid 用户 ID
     * @return 偏好记录列表
     */
    List<AiUserMcpPreference> findByUid(Long uid);

    /**
     * 查询指定用户对某个 MCP 服务的偏好记录。
     *
     * @param uid         用户 ID
     * @param mcpServerId MCP 服务 ID
     * @return 偏好记录（若未设置则为空）
     */
    Optional<AiUserMcpPreference> findByUidAndMcpServerId(Long uid, Long mcpServerId);

    /**
     * 删除与指定 MCP 服务关联的全部用户偏好记录（用于 MCP 服务删除时级联清理）。
     *
     * @param mcpServerId MCP 服务 ID
     */
    void deleteByMcpServerId(Long mcpServerId);
}

package com.sfc.ai.service;

import com.sfc.ai.model.po.AiUserMcpPreference;
import com.sfc.cloud.data.service.SfcCrudService;

import java.util.List;
import java.util.Map;

/**
 * 用户 MCP 启用偏好业务接口。
 */
public interface AiUserMcpPreferenceService extends SfcCrudService<AiUserMcpPreference> {

    /**
     * 查询指定用户对公共 MCP 服务的启用偏好映射（key: mcpServerId, value: enabled）。
     *
     * @param uid 用户 ID
     * @return 偏好映射
     */
    Map<Long, Boolean> findPreferenceMapByUid(Long uid);

    /**
     * 新增或更新指定用户对某个公共 MCP 服务的启用偏好。
     *
     * @param uid         用户 ID
     * @param mcpServerId MCP 服务 ID
     * @param enabled     是否启用
     * @return 保存后的偏好记录
     */
    AiUserMcpPreference upsertPreference(Long uid, Long mcpServerId, boolean enabled);

    /**
     * 删除指定 MCP 服务关联的全部用户偏好记录。
     *
     * @param mcpServerId MCP 服务 ID
     */
    void deleteByMcpServerId(Long mcpServerId);

    /**
     * 查询指定用户的全部偏好记录列表。
     *
     * @param uid 用户 ID
     * @return 偏好记录列表
     */
    List<AiUserMcpPreference> findByUid(Long uid);
}

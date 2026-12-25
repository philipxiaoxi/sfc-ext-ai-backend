package com.sfc.ai.service.impl;

import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.ai.repo.AiMcpServerRepo;
import com.sfc.ai.service.AiMcpServerService;
import com.sfc.ai.service.AiUserMcpPreferenceService;
import com.sfc.cloud.data.service.SfcCrudServiceImpl;
import com.sfc.common.constant.SfcUserConstants;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * AI MCP 服务配置业务实现。
 */
public class AiMcpServerServiceImpl
        extends SfcCrudServiceImpl<AiMcpServer, AiMcpServerRepo>
        implements AiMcpServerService {

    @Autowired
    private AiUserMcpPreferenceService preferenceService;

    @Override
    public List<AiMcpServer> findByUidIn(Collection<Long> uids) {
        if (uids == null || uids.isEmpty()) {
            return List.of();
        }
        return repository.findByUidIn(uids);
    }

    @Override
    public long countByUid(Long uid) {
        if (uid == null) {
            return 0;
        }
        return repository.countByUid(uid);
    }

    @Override
    public List<AiMcpServer> findEffectiveEnabledServers(Long uid) {
        if (uid == null) {
            return List.of();
        }
        List<Long> uids = uid == SfcUserConstants.PUBLIC_USER_ID
                ? List.of(SfcUserConstants.PUBLIC_USER_ID)
                : List.of(SfcUserConstants.PUBLIC_USER_ID, uid);
        List<AiMcpServer> all = repository.findByUidIn(uids);
        if (all.isEmpty()) {
            return List.of();
        }
        Map<Long, Boolean> prefMap = preferenceService.findPreferenceMapByUid(uid);
        return all.stream()
                .filter(server -> isEffectiveEnabled(server, prefMap))
                .sorted(Comparator
                        .comparingInt((AiMcpServer s) -> Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(s.getUid()) ? 0 : 1)
                        .thenComparing(AiMcpServer::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /**
     * 判断单个 MCP 服务对当前用户是否处于实际启用状态。
     *
     * @param server  MCP 服务配置
     * @param prefMap 当前用户的公共 MCP 启用偏好映射
     * @return 实际启用返回 true
     */
    private boolean isEffectiveEnabled(AiMcpServer server, Map<Long, Boolean> prefMap) {
        if (!Boolean.TRUE.equals(server.getEnabled())) {
            return false;
        }
        if (Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(server.getUid())) {
            Boolean pref = prefMap.get(server.getId());
            return pref != null ? pref : Boolean.TRUE.equals(server.getDefaultEnabled());
        }
        return true;
    }
}

package com.sfc.ai.service.impl;

import com.sfc.ai.model.po.AiUserMcpPreference;
import com.sfc.ai.repo.AiUserMcpPreferenceRepo;
import com.sfc.ai.service.AiUserMcpPreferenceService;
import com.sfc.cloud.data.service.SfcCrudServiceImpl;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户 MCP 启用偏好业务实现。
 */
public class AiUserMcpPreferenceServiceImpl
        extends SfcCrudServiceImpl<AiUserMcpPreference, AiUserMcpPreferenceRepo>
        implements AiUserMcpPreferenceService {

    @Override
    public Map<Long, Boolean> findPreferenceMapByUid(Long uid) {
        if (uid == null) {
            return Map.of();
        }
        List<AiUserMcpPreference> list = repository.findByUid(uid);
        Map<Long, Boolean> map = new HashMap<>(list.size());
        for (AiUserMcpPreference pref : list) {
            map.put(pref.getMcpServerId(), Boolean.TRUE.equals(pref.getEnabled()));
        }
        return map;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AiUserMcpPreference upsertPreference(Long uid, Long mcpServerId, boolean enabled) {
        AiUserMcpPreference pref = repository.findByUidAndMcpServerId(uid, mcpServerId)
                .orElseGet(() -> {
                    AiUserMcpPreference created = new AiUserMcpPreference();
                    created.setUid(uid);
                    created.setMcpServerId(mcpServerId);
                    return created;
                });
        pref.setEnabled(enabled);
        save(pref);
        return pref;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByMcpServerId(Long mcpServerId) {
        if (mcpServerId != null) {
            repository.deleteByMcpServerId(mcpServerId);
        }
    }

    @Override
    public List<AiUserMcpPreference> findByUid(Long uid) {
        if (uid == null) {
            return List.of();
        }
        return repository.findByUid(uid);
    }
}

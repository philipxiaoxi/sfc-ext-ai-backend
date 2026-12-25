package com.sfc.ai.controller;

import com.sfc.ai.config.AiMcpProperties;
import com.sfc.ai.constant.McpTransportType;
import com.sfc.ai.core.mcp.McpClientManager;
import com.sfc.ai.core.mcp.McpSecurityValidator;
import com.sfc.ai.identity.SfcCurrentUserSupport;
import com.sfc.ai.model.param.McpServerSaveParam;
import com.sfc.ai.model.param.McpToggleParam;
import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.ai.model.vo.McpAvailableItemVo;
import com.sfc.ai.model.vo.McpServerDetailVo;
import com.sfc.ai.model.vo.McpTestResultVo;
import com.sfc.ai.service.AiMcpServerService;
import com.sfc.ai.service.AiUserMcpPreferenceService;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI MCP 服务管理控制器。
 * <p>
 * 权限模型：
 * <ul>
 *   <li>公共 MCP（{@code uid = 0}）：仅管理员可查询完整配置与增删改；普通用户通过 {@code /available}
 *       仅能获取 ID、名称与自身启用状态，并可通过 {@code /toggle} 独立控制个人启停偏好</li>
 *   <li>个人 MCP（{@code uid > 0}）：仅归属用户本人与管理员可查看完整配置、编辑、删除与启停</li>
 *   <li>{@link McpTransportType#STDIO} 协议：后端严格限制仅管理员可保存与测试</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/ai/mcp")
public class AiMcpServerController {

    @Autowired
    private AiMcpServerService mcpServerService;

    @Autowired
    private AiUserMcpPreferenceService preferenceService;

    @Autowired
    private McpSecurityValidator securityValidator;

    @Autowired
    private McpClientManager mcpClientManager;

    @Autowired
    private AiMcpProperties mcpProperties;

    /**
     * 查询指定用户的 MCP 服务完整配置列表（管理后台传 {@code uid = 0} 查询公共列表）。
     * 查询公共或他人配置时仅限管理员。
     *
     * @param uid 可选，目标用户 ID（0 表示公共 MCP）；为空时默认当前登录用户
     * @return MCP 服务完整配置列表
     */
    @GetMapping("list")
    public SfcJsonResult<List<McpServerDetailVo>> list(@RequestParam(required = false) Long uid) {
        Long targetUid = uid != null ? uid : SfcCurrentUserSupport.getCurrentUid();
        if (targetUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        SfcUIDValidator.validateWithException(targetUid, true);
        List<McpServerDetailVo> list = mcpServerService.findByUid(targetUid).stream()
                .sorted(Comparator.comparing(AiMcpServer::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(McpServerDetailVo::from)
                .toList();
        return SfcJsonResult.getInstance(list);
    }

    /**
     * 根据 ID 查询单个 MCP 服务的完整配置（用于编辑回显）。
     * 公共 MCP 仅允许管理员查看，个人 MCP 仅允许本人或管理员查看。
     *
     * @param id MCP 服务主键 ID
     * @return MCP 服务完整配置
     */
    @GetMapping("get")
    public SfcJsonResult<McpServerDetailVo> get(@RequestParam Long id) {
        AiMcpServer server = mcpServerService.findById(id);
        if (server == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }
        SfcUIDValidator.validateWithException(server.getUid(), true);
        return SfcJsonResult.getInstance(McpServerDetailVo.from(server));
    }

    /**
     * 查询当前登录用户在 AI 对话框中可见的全部 MCP 服务（公共全局启用 + 个人全部）及其生效启用状态。
     * <p>
     * 公共 MCP 仅暴露 ID、名称、简要描述与当前用户的启用状态，绝不下发 URL、请求头、命令等敏感信息。
     *
     * @return 按公共在前、个人在后排序的可用 MCP 摘要列表
     */
    @GetMapping("available")
    public SfcJsonResult<List<McpAvailableItemVo>> available() {
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        List<Long> uids = currentUid == SfcUserConstants.PUBLIC_USER_ID
                ? List.of(SfcUserConstants.PUBLIC_USER_ID)
                : List.of(SfcUserConstants.PUBLIC_USER_ID, currentUid);
        List<AiMcpServer> servers = mcpServerService.findByUidIn(uids);
        if (servers.isEmpty()) {
            return SfcJsonResult.getInstance(List.of());
        }

        Map<Long, Boolean> prefMap = preferenceService.findPreferenceMapByUid(currentUid);

        List<McpAvailableItemVo> items = servers.stream()
                // 管理员全局停用的公共 MCP 不对普通用户展示
                .filter(s -> !isPublic(s) || Boolean.TRUE.equals(s.getEnabled()))
                .sorted(Comparator
                        .comparingInt((AiMcpServer s) -> isPublic(s) ? 0 : 1)
                        .thenComparing(AiMcpServer::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(s -> toAvailableItem(s, prefMap))
                .toList();

        return SfcJsonResult.getInstance(items);
    }

    /**
     * 新增或编辑 MCP 服务配置。
     * <p>
     * 保存完成后自动使该 MCP 的缓存连接失效，确保下次对话使用最新配置。
     *
     * @param param MCP 配置表单参数
     * @return 保存后的完整配置详情
     */
    @PostMapping("save")
    @Transactional(rollbackFor = Exception.class)
    public SfcJsonResult<McpServerDetailVo> save(@RequestBody McpServerSaveParam param) {
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        boolean isAdmin = SfcCurrentUserSupport.currentIsAdmin();

        AiMcpServer entity;
        Long targetUid;
        if (param.getId() != null) {
            entity = mcpServerService.findById(param.getId());
            if (entity == null) {
                throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
            }
            SfcUIDValidator.validateWithException(entity.getUid(), true);
            targetUid = entity.getUid();
        } else {
            targetUid = param.getUid() != null ? param.getUid() : currentUid;
            SfcUIDValidator.validateWithException(targetUid, true);
            // 限制普通用户的个人 MCP 数量上限
            if (!isAdmin && targetUid != SfcUserConstants.PUBLIC_USER_ID) {
                int maxLimit = mcpProperties.getMaxPersonalServersPerUser();
                if (maxLimit > 0 && mcpServerService.countByUid(targetUid) >= maxLimit) {
                    throw new SfcJsonException(400, "个人 MCP 服务数量已达上限（最多 " + maxLimit + " 个）");
                }
            }
            entity = new AiMcpServer();
            entity.setUid(targetUid);
        }

        boolean targetIsPublic = targetUid == SfcUserConstants.PUBLIC_USER_ID;
        securityValidator.validateParam(param, true, isAdmin, isAdmin);

        applyParamToEntity(entity, param, targetIsPublic);
        mcpServerService.save(entity);
        mcpClientManager.invalidate(entity.getId());

        return SfcJsonResult.getInstance(McpServerDetailVo.from(entity));
    }

    /**
     * 删除指定 MCP 服务，同时释放连接池缓存并级联清理用户启用偏好。
     *
     * @param id MCP 服务主键 ID
     * @return 空成功响应
     */
    @PostMapping("delete")
    @Transactional(rollbackFor = Exception.class)
    public SfcJsonResult<?> delete(@RequestParam Long id) {
        AiMcpServer server = mcpServerService.findById(id);
        if (server != null) {
            SfcUIDValidator.validateWithException(server.getUid(), true);
            mcpClientManager.invalidate(id);
            preferenceService.deleteByMcpServerId(id);
            mcpServerService.delete(id);
        }
        return SfcJsonResult.emptySuccess();
    }

    /**
     * 切换当前用户对指定 MCP 服务的启用/停用状态。
     * <ul>
     *   <li>公共 MCP：写入或更新当前用户独立的偏好覆盖记录，不影响管理员与其他用户</li>
     *   <li>个人 MCP：直接更新该 MCP 服务自身的启用状态，并在停用时释放其连接缓存</li>
     * </ul>
     *
     * @param param 切换请求参数
     * @return 更新后的可用项摘要
     */
    @PostMapping("toggle")
    @Transactional(rollbackFor = Exception.class)
    public SfcJsonResult<McpAvailableItemVo> toggle(@RequestBody McpToggleParam param) {
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        if (param == null || param.getMcpServerId() == null || param.getEnabled() == null) {
            throw new SfcJsonException(400, "缺少必填参数 mcpServerId 或 enabled");
        }

        AiMcpServer server = mcpServerService.findById(param.getMcpServerId());
        if (server == null) {
            throw new SfcJsonException(SfcCommonError.RESOURCE_NOT_FOUND);
        }

        boolean enabled = Boolean.TRUE.equals(param.getEnabled());
        if (isPublic(server)) {
            if (!Boolean.TRUE.equals(server.getEnabled())) {
                throw new SfcJsonException(400, "该公共 MCP 服务已被管理员停用");
            }
            preferenceService.upsertPreference(currentUid, server.getId(), enabled);
        } else {
            SfcUIDValidator.validateWithException(server.getUid(), true);
            server.setEnabled(enabled);
            mcpServerService.save(server);
            if (!enabled) {
                mcpClientManager.invalidate(server.getId());
            }
        }

        McpAvailableItemVo vo = new McpAvailableItemVo();
        vo.setId(server.getId());
        vo.setName(server.getName());
        vo.setDescription(isPublic(server) ? null : server.getDescription());
        vo.setIsPublic(isPublic(server));
        vo.setEnabled(enabled);
        return SfcJsonResult.getInstance(vo);
    }

    /**
     * 使用表单填写的参数临时测试 MCP 连接并拉取服务端工具列表（无需先保存落库）。
     *
     * @param param 表单参数
     * @return 测试连接结果
     */
    @PostMapping("test")
    public SfcJsonResult<McpTestResultVo> test(@RequestBody McpServerSaveParam param) {
        Long currentUid = SfcCurrentUserSupport.getCurrentUid();
        if (currentUid == null) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        boolean isAdmin = SfcCurrentUserSupport.currentIsAdmin();
        McpTestResultVo result = mcpClientManager.testConnection(param, isAdmin, isAdmin);
        return SfcJsonResult.getInstance(result);
    }

    /**
     * 将校验通过的表单参数写入实体，按传输协议清理无关字段并归一化 JSON 集合。
     */
    private void applyParamToEntity(AiMcpServer entity, McpServerSaveParam param, boolean targetIsPublic) {
        entity.setName(param.getName().trim());
        entity.setDescription(SfcStringUtils.hasText(param.getDescription()) ? param.getDescription().trim() : null);
        entity.setTransportType(param.getTransportType());
        entity.setTimeoutSeconds(param.getTimeoutSeconds());
        entity.setEnabled(param.getEnabled() != null ? param.getEnabled() : Boolean.TRUE);
        entity.setDefaultEnabled(targetIsPublic && Boolean.TRUE.equals(param.getDefaultEnabled()));

        if (param.getTransportType() == McpTransportType.STDIO) {
            entity.setUrl(null);
            entity.setHeaders(null);
            entity.setCommand(param.getCommand().trim());
            List<String> cleanArgs = param.getArgs() == null
                    ? List.of()
                    : param.getArgs().stream().filter(a -> a != null && !a.isEmpty()).toList();
            entity.setArgs(cleanArgs.isEmpty() ? null : SfcMapperHolder.toJsonNoEx(cleanArgs));
            Map<String, String> cleanEnv = cleanMap(param.getEnv());
            entity.setEnv(cleanEnv.isEmpty() ? null : SfcMapperHolder.toJsonNoEx(cleanEnv));
        } else {
            entity.setUrl(param.getUrl().trim());
            Map<String, String> cleanHeaders = cleanMap(param.getHeaders());
            entity.setHeaders(cleanHeaders.isEmpty() ? null : SfcMapperHolder.toJsonNoEx(cleanHeaders));
            entity.setCommand(null);
            entity.setArgs(null);
            entity.setEnv(null);
        }
    }

    /**
     * 将实体转换为 AI 对话框最小展示项；公共 MCP 仅暴露 id 与名称（不含描述以外或任何配置细节）。
     */
    private McpAvailableItemVo toAvailableItem(AiMcpServer server, Map<Long, Boolean> prefMap) {
        boolean pub = isPublic(server);
        McpAvailableItemVo vo = new McpAvailableItemVo();
        vo.setId(server.getId());
        vo.setName(server.getName());
        vo.setIsPublic(pub);
        if (pub) {
            // 公共 MCP 仅向普通用户暴露最小标识与启用状态，防止描述或配置中泄露内网/密钥信息
            vo.setDescription(null);
            Boolean pref = prefMap.get(server.getId());
            vo.setEnabled(pref != null ? pref : Boolean.TRUE.equals(server.getDefaultEnabled()));
        } else {
            vo.setDescription(server.getDescription());
            vo.setEnabled(Boolean.TRUE.equals(server.getEnabled()));
        }
        return vo;
    }

    private static boolean isPublic(AiMcpServer server) {
        return Long.valueOf(SfcUserConstants.PUBLIC_USER_ID).equals(server.getUid());
    }

    private static Map<String, String> cleanMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> cleaned = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (SfcStringUtils.hasText(k)) {
                cleaned.put(k.trim(), v != null ? v : "");
            }
        });
        return cleaned;
    }
}

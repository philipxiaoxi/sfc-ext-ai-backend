package com.sfc.ai.model.vo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.sfc.ai.constant.McpTransportType;
import com.sfc.ai.model.po.AiMcpServer;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import lombok.Data;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * MCP 服务完整配置详情 VO（仅返回给数据归属用户本人或管理员）。
 */
@Data
public class McpServerDetailVo {

    /**
     * 主键 ID
     */
    private Long id;

    /**
     * 归属用户 ID（0 表示公共 MCP）
     */
    private Long uid;

    /**
     * 显示名称
     */
    private String name;

    /**
     * 简要描述
     */
    private String description;

    /**
     * 传输协议类型
     */
    private McpTransportType transportType;

    /**
     * 远程服务地址
     */
    private String url;

    /**
     * 自定义请求头键值对
     */
    private Map<String, String> headers;

    /**
     * STDIO 启动命令
     */
    private String command;

    /**
     * STDIO 命令参数列表
     */
    private List<String> args;

    /**
     * STDIO 环境变量键值对
     */
    private Map<String, String> env;

    /**
     * 请求超时时间（秒）
     */
    private Integer timeoutSeconds;

    /**
     * 启用状态
     */
    private Boolean enabled;

    /**
     * 是否默认对普通用户启用（仅公共 MCP 有效）
     */
    private Boolean defaultEnabled;

    /**
     * 创建时间
     */
    private Date createAt;

    /**
     * 更新时间
     */
    private Date updateAt;

    /**
     * 从实体转换为详情 VO。
     *
     * @param entity MCP 服务实体
     * @return 详情 VO
     */
    public static McpServerDetailVo from(AiMcpServer entity) {
        McpServerDetailVo vo = new McpServerDetailVo();
        vo.setId(entity.getId());
        vo.setUid(entity.getUid());
        vo.setName(entity.getName());
        vo.setDescription(entity.getDescription());
        vo.setTransportType(entity.getTransportType());
        vo.setUrl(entity.getUrl());
        vo.setHeaders(parseMap(entity.getHeaders()));
        vo.setCommand(entity.getCommand());
        vo.setArgs(parseList(entity.getArgs()));
        vo.setEnv(parseMap(entity.getEnv()));
        vo.setTimeoutSeconds(entity.getTimeoutSeconds());
        vo.setEnabled(Boolean.TRUE.equals(entity.getEnabled()));
        vo.setDefaultEnabled(Boolean.TRUE.equals(entity.getDefaultEnabled()));
        vo.setCreateAt(entity.getCreateAt());
        vo.setUpdateAt(entity.getUpdateAt());
        return vo;
    }

    /**
     * 解析 JSON 字符串为键值映射。
     *
     * @param json JSON 字符串
     * @return 解析结果，无效或为空时返回空映射
     */
    public static Map<String, String> parseMap(String json) {
        if (!SfcStringUtils.hasText(json)) {
            return Collections.emptyMap();
        }
        try {
            Map<String, String> map = SfcMapperHolder.mapper.readValue(json, new TypeReference<Map<String, String>>() {});
            return map != null ? map : Collections.emptyMap();
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    /**
     * 解析 JSON 字符串为字符串列表。
     *
     * @param json JSON 字符串
     * @return 解析结果，无效或为空时返回空列表
     */
    public static List<String> parseList(String json) {
        if (!SfcStringUtils.hasText(json)) {
            return Collections.emptyList();
        }
        try {
            List<String> list = SfcMapperHolder.mapper.readValue(json, new TypeReference<List<String>>() {});
            return list != null ? list : Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}

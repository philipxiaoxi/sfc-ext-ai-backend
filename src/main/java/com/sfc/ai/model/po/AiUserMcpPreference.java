package com.sfc.ai.model.po;

import com.sfc.cloud.data.model.SfcAuditModel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/**
 * 用户对公共 MCP 服务的个人启用偏好记录。
 * <p>
 * 普通用户可在 AI 对话框中独立开启或关闭管理员配置的公共 MCP 服务，
 * 而不影响管理员全局配置及其他用户。
 */
@Getter
@Setter
@Entity
@Table(name = "ai_user_mcp_preference",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_ai_user_mcp_pref_uid_server", columnNames = {"uid", "mcpServerId"})
        },
        indexes = {
                @Index(name = "idx_ai_user_mcp_pref_uid", columnList = "uid"),
                @Index(name = "idx_ai_user_mcp_pref_server", columnList = "mcpServerId")
        })
public class AiUserMcpPreference extends SfcAuditModel {

    /**
     * 关联的 MCP 服务主键 ID（对应 {@link AiMcpServer#getId()}）
     */
    @Column(nullable = false)
    private Long mcpServerId;

    /**
     * 该用户对此 MCP 服务的启用状态
     */
    @Column(nullable = false)
    private Boolean enabled;
}

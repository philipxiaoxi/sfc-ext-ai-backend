package com.sfc.ai.core.mcp;

import com.sfc.ai.config.AiMcpProperties;
import com.sfc.ai.constant.McpTransportType;
import com.sfc.ai.model.param.McpServerSaveParam;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import lombok.RequiredArgsConstructor;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;

/**
 * MCP 服务参数与网络安全校验器。
 * <p>
 * 负责在保存、测试连接及运行时建立连接前执行统一校验：
 * <ul>
 *   <li>权限校验：{@link McpTransportType#STDIO} 仅允许管理员使用</li>
 *   <li>协议与必填项校验：名称、URL / Command、超时范围、请求头合法性</li>
 *   <li>SSRF 防护：当 {@link AiMcpProperties#isAllowPrivateNetwork()} 为 false 且非管理员公共服务时，
 *       解析目标主机 DNS 并拒绝环回、私网、链路本地、多播、CGNAT、IPv6 ULA 等非公网地址</li>
 * </ul>
 */
@RequiredArgsConstructor
public class McpSecurityValidator {

    private final AiMcpProperties properties;

    /**
     * 校验保存或测试连接的表单参数。
     *
     * @param param         MCP 配置参数
     * @param requireName   是否要求名称必填（保存时为 true，纯测试连接可为 false）
     * @param isAdmin       当前操作者是否为管理员
     * @param bypassSsrf    是否豁免内网 SSRF 校验（管理员公共 MCP 或管理员身份测试时为 true）
     */
    public void validateParam(McpServerSaveParam param, boolean requireName, boolean isAdmin, boolean bypassSsrf) {
        if (param == null) {
            throw new SfcJsonException(400, "MCP 配置参数不能为空");
        }
        if (requireName && !SfcStringUtils.hasText(param.getName())) {
            throw new SfcJsonException(400, "MCP 服务名称不能为空");
        }
        if (param.getName() != null && param.getName().trim().length() > 128) {
            throw new SfcJsonException(400, "MCP 服务名称长度不能超过 128 个字符");
        }
        if (param.getDescription() != null && param.getDescription().length() > 512) {
            throw new SfcJsonException(400, "MCP 服务描述长度不能超过 512 个字符");
        }
        McpTransportType type = param.getTransportType();
        if (type == null) {
            throw new SfcJsonException(400, "请选择传输协议类型");
        }
        validateTimeout(param.getTimeoutSeconds());

        if (type == McpTransportType.STDIO) {
            if (!isAdmin) {
                throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN.getCode(), "仅管理员允许配置或测试 STDIO 类型的 MCP 服务");
            }
            validateStdio(param.getCommand(), param.getEnv());
        } else {
            validateRemoteUrl(param.getUrl(), bypassSsrf);
            validateHeaders(param.getHeaders());
        }
    }

    /**
     * 校验远程 MCP URL 合法性及 SSRF 边界。
     *
     * @param rawUrl     用户配置的 URL
     * @param bypassSsrf 是否跳过内网地址限制（管理员公共服务不受限）
     */
    public void validateRemoteUrl(String rawUrl, boolean bypassSsrf) {
        if (!SfcStringUtils.hasText(rawUrl)) {
            throw new SfcJsonException(400, "远程 MCP 服务地址不能为空");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new SfcJsonException(400, "无效的 URL 格式: " + e.getMessage());
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new SfcJsonException(400, "远程 MCP 地址仅支持 http 或 https 协议");
        }
        String host = uri.getHost();
        if (!SfcStringUtils.hasText(host)) {
            throw new SfcJsonException(400, "远程 MCP 地址缺少有效主机名");
        }
        if (bypassSsrf || properties.isAllowPrivateNetwork()) {
            return;
        }
        validatePublicHost(host);
    }

    /**
     * 校验主机名解析出的全部 IP 均为公网可路由地址，防止内网探测与 DNS 重绑定攻击。
     *
     * @param host 主机名或 IP 字面量
     */
    private void validatePublicHost(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new SfcJsonException(400, "无法解析主机地址: " + host);
        }
        if (addresses.length == 0) {
            throw new SfcJsonException(400, "无法解析主机地址: " + host);
        }
        for (InetAddress address : addresses) {
            if (isDisallowedPrivateAddress(address)) {
                throw new SfcJsonException(403, "系统已禁止普通用户连接本机或内网地址的 MCP 服务: " + host);
            }
        }
    }

    /**
     * 判断 IP 地址是否属于环回、私网、链路本地、未指定、多播、CGNAT 或 IPv6 ULA 等受限地址。
     *
     * @param address 已解析的网络地址
     * @return 若受限返回 true
     */
    public static boolean isDisallowedPrivateAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // 0.0.0.0/8（当前网络）
            if (b0 == 0) {
                return true;
            }
            // 100.64.0.0/10（运营商级 NAT / CGNAT，常用于云内网与容器网络）
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
            // 198.18.0.0/15（基准测试保留段）
            if (b0 == 198 && (b1 == 18 || b1 == 19)) {
                return true;
            }
            // 240.0.0.0/4（保留地址）
            if (b0 >= 240) {
                return true;
            }
        } else if (bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            // fc00::/7（IPv6 唯一本地地址 ULA）
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验 STDIO 启动命令与环境变量。
     *
     * @param command 启动命令
     * @param env     环境变量键值对
     */
    private void validateStdio(String command, Map<String, String> env) {
        if (!SfcStringUtils.hasText(command)) {
            throw new SfcJsonException(400, "STDIO 启动命令不能为空");
        }
        if (command.contains("\r") || command.contains("\n") || command.indexOf('\0') >= 0) {
            throw new SfcJsonException(400, "STDIO 启动命令包含非法控制字符");
        }
        if (env != null) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                if (!SfcStringUtils.hasText(entry.getKey())) {
                    throw new SfcJsonException(400, "环境变量名称不能为空");
                }
                if (entry.getKey().contains("=") || entry.getKey().contains("\0")) {
                    throw new SfcJsonException(400, "环境变量名称包含非法字符: " + entry.getKey());
                }
            }
        }
    }

    /**
     * 校验自定义 HTTP 请求头，防止 CRLF 注入。
     *
     * @param headers 自定义请求头映射
     */
    private void validateHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (!SfcStringUtils.hasText(key)) {
                throw new SfcJsonException(400, "自定义请求头名称不能为空");
            }
            if (containsCrlf(key) || (value != null && containsCrlf(value))) {
                throw new SfcJsonException(400, "自定义请求头包含非法换行符");
            }
        }
    }

    /**
     * 校验超时时间范围。
     *
     * @param timeoutSeconds 超时时间（秒，可为空）
     */
    private void validateTimeout(Integer timeoutSeconds) {
        if (timeoutSeconds == null) {
            return;
        }
        int max = Math.max(1, properties.getMaxTimeoutSeconds());
        if (timeoutSeconds < 1 || timeoutSeconds > max) {
            throw new SfcJsonException(400, "超时时间必须在 1 ~ " + max + " 秒之间");
        }
    }

    private static boolean containsCrlf(String s) {
        return s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0;
    }
}

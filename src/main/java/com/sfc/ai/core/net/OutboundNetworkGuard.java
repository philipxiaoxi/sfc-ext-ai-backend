package com.sfc.ai.core.net;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 服务端出站请求的共享网络地址校验工具。
 * <p>
 * 集中提供主机解析与私网/环回/链路本地等受限地址判断，供 MCP 与 LLM 模型发现等出站能力复用。
 */
public final class OutboundNetworkGuard {

    /**
     * 工具类不允许实例化。
     */
    private OutboundNetworkGuard() {
    }

    /**
     * 解析主机名对应的全部 IP 地址。
     *
     * @param host 主机名或 IP 字面量
     * @return 非空的地址数组
     * @throws UnknownHostException 无法解析或解析结果为空时抛出
     */
    public static InetAddress[] resolveAllAddresses(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException(host);
        }
        return addresses;
    }

    /**
     * 判断地址列表中是否包含任一受限地址。
     *
     * @param addresses 待检查的地址数组
     * @return 包含任一受限地址时返回 {@code true}
     */
    public static boolean hasDisallowedAddress(InetAddress[] addresses) {
        if (addresses == null) {
            return false;
        }
        for (InetAddress address : addresses) {
            if (isDisallowedPrivateAddress(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断 IP 地址是否属于环回、私网、链路本地、未指定、多播、CGNAT 或 IPv6 ULA 等受限地址。
     *
     * @param address 已解析的网络地址
     * @return 若受限返回 {@code true}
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
            return b0 == 0 // 0.0.0.0/8（当前网络）
                    || b0 == 100 && b1 >= 64 && b1 <= 127 // 100.64.0.0/10（运营商级 NAT / CGNAT）
                    || b0 == 198 && (b1 == 18 || b1 == 19) // 198.18.0.0/15（基准测试保留段）
                    || b0 >= 240; // 240.0.0.0/4（保留地址）
        } else if (bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            // fc00::/7（IPv6 唯一本地地址 ULA）
            return (b0 & 0xFE) == 0xFC;
        }
        return false;
    }
}

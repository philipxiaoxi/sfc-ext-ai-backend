package com.sfc.ai.constant;

import com.sfc.common.constant.SfcUserConstants;
import lombok.Getter;

import java.util.Optional;

/**
 * 网盘类型。
 *
 * <p>用于附件引用、工具参数等协议值及网盘 UID 解析。</p>
 */
@Getter
public enum NetdiskType {

    /** 公共网盘，对应 UID {@link SfcUserConstants#PUBLIC_USER_ID}。 */
    PUBLIC("public"),

    /** 当前用户的私人网盘。 */
    PRIVATE("private");

    /** 协议与工具参数中的网盘类型值。 */
    private final String value;

    NetdiskType(String value) {
        this.value = value;
    }

    /**
     * 按协议值精确查找网盘类型，不抛出异常。
     *
     * @param value 网盘类型字符串
     * @return 匹配的网盘类型；未知时为空
     */
    public static Optional<NetdiskType> findByValue(String value) {
        if (value != null) {
            for (NetdiskType type : values()) {
                if (type.value.equals(value)) {
                    return Optional.of(type);
                }
            }
        }
        return Optional.empty();
    }
}

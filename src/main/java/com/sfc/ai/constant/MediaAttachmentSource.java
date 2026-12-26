package com.sfc.ai.constant;

import com.sfc.common.exception.SfcJsonException;

/**
 * 媒体附件的来源类型。
 */
public enum MediaAttachmentSource {

    /** 来自网盘的图片（用户显式选择或 AI 工具读取）。 */
    NETDISK("netdisk"),

    /** 用户通过 AI 对话框上传的附件。 */
    UPLOAD("attachment");

    /** 请求协议中的来源值。 */
    private final String value;

    MediaAttachmentSource(String value) {
        this.value = value;
    }

    /**
     * 获取来源协议值。
     *
     * @return 来源字符串
     */
    public String getValue() {
        return value;
    }

    /**
     * 按协议值解析附件来源。
     *
     * @param value 来源字符串
     * @return 对应的来源类型
     */
    public static MediaAttachmentSource fromValue(String value) {
        if (value != null) {
            for (MediaAttachmentSource source : values()) {
                if (source.value.equalsIgnoreCase(value.trim())) {
                    return source;
                }
            }
        }
        throw new SfcJsonException(400, "不支持的附件来源: " + value);
    }
}

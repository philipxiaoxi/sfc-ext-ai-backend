package com.sfc.ai.constant;

import com.sfc.common.exception.SfcJsonException;

import java.util.Optional;

/**
 * AI 对话可直接发送给模型的媒体模态。
 *
 * <p>当前只启用 {@link #IMAGE}；后续音频、视频等类型在此扩展，
 * 并配套新的输入策略、适配器能力与前端渲染器。</p>
 */
public enum MediaModality {

    /** 图片输入。 */
    IMAGE("image", "图片");

    /** 与模型 inputModalities 配置值及协议 JSON 一致的模态标识。 */
    private final String value;

    /** 中文展示名称。 */
    private final String displayName;

    MediaModality(String value, String displayName) {
        this.value = value;
        this.displayName = displayName;
    }

    /**
     * 获取模态标识。
     *
     * @return 模态标识字符串
     */
    public String getValue() {
        return value;
    }

    /**
     * 获取中文展示名称。
     *
     * @return 中文名称
     */
    public String getDisplayName() {
        return displayName;
    }

    /**
     * 按协议值解析模态。
     *
     * @param value 模态字符串
     * @return 对应的媒体模态
     * @throws SfcJsonException 模态为空或暂不支持时抛出
     */
    public static MediaModality fromValue(String value) {
        return findByValue(value)
                .orElseThrow(() -> new SfcJsonException(400, "暂不支持该附件类型: " + value));
    }

    /**
     * 按协议值查找模态，不抛出异常。
     *
     * @param value 模态字符串
     * @return 匹配的媒体模态；未知时为空
     */
    public static Optional<MediaModality> findByValue(String value) {
        if (value != null) {
            for (MediaModality modality : values()) {
                if (modality.value.equalsIgnoreCase(value.trim())) {
                    return Optional.of(modality);
                }
            }
        }
        return Optional.empty();
    }
}

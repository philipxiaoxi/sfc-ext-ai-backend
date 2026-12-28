package com.sfc.ai.constant;

import com.sfc.common.exception.SfcJsonException;
import lombok.Getter;

import java.util.Optional;

/**
 * LLM 输入模态。
 *
 * <p>覆盖模型 {@code inputModalities} 配置及 OpenRouter 元数据
 * {@code architecture.input_modalities} 的已知取值，未知模态在模型配置中按原字符串保留。
 * 当前 AI 服务仅启用 {@link #IMAGE} 的附件输入策略，其余模态仅用于模型能力声明；
 * 后续启用时配套新的输入策略、适配器能力与前端渲染器。</p>
 */
@Getter
public enum MediaModality {

    /** 文本输入。 */
    TEXT("text", "文本"),

    /** 图片输入。 */
    IMAGE("image", "图片"),

    /** 文件输入。 */
    FILE("file", "文件"),

    /** 音频输入。 */
    AUDIO("audio", "音频"),

    /** 视频输入。 */
    VIDEO("video", "视频");

    /** 与模型 inputModalities 配置值及协议 JSON 一致的模态标识。 */
    private final String value;

    /**
     * 中文展示名称。
     */
    private final String displayName;

    MediaModality(String value, String displayName) {
        this.value = value;
        this.displayName = displayName;
    }

    /**
     * 按协议值解析已知输入模态。
     *
     * @param value 模态字符串
     * @return 对应的输入模态
     * @throws SfcJsonException 模态为空或不在已知取值中时抛出
     */
    public static MediaModality fromValue(String value) {
        return findByValue(value)
                .orElseThrow(() -> new SfcJsonException(400, "暂不支持该附件类型: " + value));
    }

    /**
     * 按协议值查找已知输入模态，不抛出异常。
     *
     * @param value 模态字符串
     * @return 匹配的输入模态；未知时为空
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

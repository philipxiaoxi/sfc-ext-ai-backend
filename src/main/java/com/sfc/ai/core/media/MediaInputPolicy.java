package com.sfc.ai.core.media;

import com.sfc.ai.constant.MediaModality;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

import java.io.IOException;

/**
 * 一种媒体模态接入模型输入时的策略。
 *
 * <p>后续新增音频、视频等模态时实现该接口并注册为 Spring Bean，
 * 即可接入统一的附件校验、单轮限额与历史元数据链路。</p>
 */
public interface MediaInputPolicy {

    /**
     * 获取该策略对应的媒体模态。
     *
     * @return 媒体模态
     */
    MediaModality modality();

    /**
     * 获取每个用户轮次允许新增的最大附件数量。
     *
     * @return 单轮最大数量
     */
    int maxPerTurn();

    /**
     * 获取单个附件允许的最大原始字节数。
     *
     * @return 单文件最大字节数
     */
    long maxSingleBytes();

    /**
     * 获取每个用户轮次新增附件允许的合计原始字节数。
     *
     * @return 单轮合计最大字节数
     */
    long maxTotalBytes();

    /**
     * 根据文件内容识别允许直接送入模型的 MIME 类型。
     *
     * @param content 待识别的文件资源，实现应按需有界读取
     * @return 识别出的 MIME 类型；不属于该模态允许格式时返回 null
     * @throws IOException 读取文件内容失败时抛出
     */
    @Nullable
    String detectMimeType(Resource content) throws IOException;
}

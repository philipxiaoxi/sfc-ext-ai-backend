package com.sfc.ai.core.media;

import com.sfc.ai.config.AiAttachmentProperties;
import com.sfc.ai.constant.MediaModality;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 图片模态输入策略。
 *
 * <p>按文件内容魔数识别 JPEG、PNG、WebP、GIF，不信任文件名扩展名或客户端声明的 MIME。</p>
 */
public class ImageMediaInputPolicy implements MediaInputPolicy {

    /** 图片格式识别所需读取的最大文件头字节数。 */
    private static final int MAX_HEADER_BYTES = 12;

    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    /** 限制配置。 */
    private final AiAttachmentProperties.ImageLimits limits;

    /**
     * 构造图片输入策略。
     *
     * @param properties 附件配置
     */
    public ImageMediaInputPolicy(AiAttachmentProperties properties) {
        this.limits = properties.getImage();
    }

    @Override
    public MediaModality modality() {
        return MediaModality.IMAGE;
    }

    @Override
    public int maxPerTurn() {
        return limits.getMaxPerTurn();
    }

    @Override
    public long maxSingleBytes() {
        return limits.getMaxSingleBytes();
    }

    @Override
    public long maxTotalBytes() {
        return limits.getMaxTotalBytes();
    }

    @Override
    public @Nullable String detectMimeType(Resource content) throws IOException {
        if (content == null) {
            return null;
        }
        byte[] header;
        try (InputStream input = content.getInputStream()) {
            header = input.readNBytes(MAX_HEADER_BYTES);
        }
        if (header.length < 3) {
            return null;
        }
        if (startsWith(header, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
            return "image/jpeg";
        }
        if (startsWith(header, PNG_SIGNATURE)) {
            return "image/png";
        }
        if (startsWith(header, "GIF87a".getBytes(StandardCharsets.US_ASCII))
                || startsWith(header, "GIF89a".getBytes(StandardCharsets.US_ASCII))) {
            return "image/gif";
        }
        if (header.length >= 12
                && startsWith(header, "RIFF".getBytes(StandardCharsets.US_ASCII))
                && matchesAt(header, 8, "WEBP".getBytes(StandardCharsets.US_ASCII))) {
            return "image/webp";
        }
        return null;
    }

    /**
     * 判断内容是否以指定字节序列开头。
     *
     * @param content 文件内容
     * @param prefix  前缀字节
     * @return 匹配时为 true
     */
    private static boolean startsWith(byte[] content, byte[] prefix) {
        return matchesAt(content, 0, prefix);
    }

    /**
     * 判断内容在指定偏移处是否与目标字节一致。
     *
     * @param content 文件内容
     * @param offset  起始偏移
     * @param target  目标字节
     * @return 匹配时为 true
     */
    private static boolean matchesAt(byte[] content, int offset, byte[] target) {
        if (content.length < offset + target.length) {
            return false;
        }
        for (int i = 0; i < target.length; i++) {
            if (content[offset + i] != target[i]) {
                return false;
            }
        }
        return true;
    }
}

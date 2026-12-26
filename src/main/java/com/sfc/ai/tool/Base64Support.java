package com.sfc.ai.tool;

import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import okhttp3.MediaType;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.function.LongConsumer;

/**
 * Base64 工具共享的编码、MIME 校验与流式处理逻辑。
 */
final class Base64Support {

    /** 普通 Base64 格式标识。 */
    static final String FORMAT_BASE64 = "base64";

    /** Data URL 格式标识。 */
    static final String FORMAT_DATA_URI = "data-uri";

    /** 文本来源未显式指定 MIME 时的默认值。 */
    static final String DEFAULT_TEXT_MIME_TYPE = "text/plain;charset=UTF-8";

    /** 网盘文件来源未显式指定 MIME 时的默认值。 */
    static final String DEFAULT_FILE_MIME_TYPE = "application/octet-stream";

    /** 流式编码时读取源数据的缓冲区大小（3 的倍数，减少 Base64 编码尾部拼接）。 */
    private static final int STREAM_BUFFER_SIZE = 24 * 1024;

    /**
     * 工具类不允许实例化。
     */
    private Base64Support() {
    }

    /**
     * 已校验的编码输出选项。
     *
     * @param dataUri  是否输出 Data URL
     * @param mimeType 最终使用的 MIME 类型
     * @param format   输出格式标识：{@code base64} 或 {@code data-uri}
     * @param prefix   正文前缀；纯 Base64 时为空字符串
     */
    record EncodingOptions(boolean dataUri, String mimeType, String format, String prefix) {
    }

    /**
     * 校验 MIME 类型与 Data URL 选项，并生成本次编码的输出配置。
     *
     * @param dataUri     是否输出 Data URL；为 null 时按 false 处理
     * @param rawMimeType 调用方显式传入的 MIME 类型，可为 null 或空白
     * @param textSource  来源是否为纯文本（决定缺省 MIME）
     * @return 已校验的编码选项
     * @throws SfcJsonException 显式 MIME 类型非法时抛出
     */
    static EncodingOptions resolveOptions(Boolean dataUri, String rawMimeType, boolean textSource) {
        boolean useDataUri = Boolean.TRUE.equals(dataUri);
        String mimeType = SfcStringUtils.hasText(rawMimeType) ? rawMimeType.trim()
                : textSource ? DEFAULT_TEXT_MIME_TYPE : DEFAULT_FILE_MIME_TYPE;
        MediaType parsed = MediaType.parse(mimeType);
        if (parsed == null || !SfcStringUtils.hasText(parsed.type()) || !SfcStringUtils.hasText(parsed.subtype())) {
            throw new SfcJsonException(400, "mimeType 非法: " + rawMimeType);
        }
        String format = useDataUri ? FORMAT_DATA_URI : FORMAT_BASE64;
        String prefix = useDataUri ? "data:" + mimeType + ";base64," : "";
        return new EncodingOptions(useDataUri, mimeType, format, prefix);
    }

    /**
     * 计算给定源字节数按标准 Base64 编码后的字符数（含填充）。
     *
     * @param sourceBytes 源字节数；为负数表示大小未知
     * @return 编码后的字符数；大小未知时返回 -1
     */
    static long encodedLength(long sourceBytes) {
        if (sourceBytes < 0) {
            return -1L;
        }
        return ((sourceBytes + 2L) / 3L) * 4L;
    }

    /**
     * 将完整源字节编码为 String，并按选项添加 Data URL 前缀。
     *
     * @param source  源字节
     * @param options 编码选项
     * @return 最终 Base64 或 Data URL 文本
     */
    static String encodeToString(byte[] source, EncodingOptions options) {
        return options.prefix() + Base64.getEncoder().encodeToString(source);
    }

    /**
     * 不关闭底层输出流地写入标准 Base64 文本，编码器关闭时补齐尾部填充。
     *
     * @param input          源数据输入流（由调用方负责关闭）
     * @param output         目标输出流（本方法不会关闭它）
     * @param onSourceBytes  每读取一段源字节时的回调，可用于计数与限额校验
     * @throws IOException 读取源数据或写入目标流失败时抛出
     */
    static void writeBase64Stream(InputStream input, OutputStream output,
                                  LongConsumer onSourceBytes) throws IOException {
        OutputStream nonClosing = new NonClosingOutputStream(output);
        try (OutputStream encoder = Base64.getEncoder().wrap(nonClosing)) {
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            int length;
            while ((length = input.read(buffer)) != -1) {
                if (length == 0) {
                    continue;
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Base64 编码已中断");
                }
                onSourceBytes.accept(length);
                encoder.write(buffer, 0, length);
            }
        }
    }

    /**
     * 在配置的临时目录中创建临时文件；目录留空时使用 {@code java.io.tmpdir}。
     *
     * @param configuredDir 配置的临时目录，可为空
     * @param prefix        临时文件名前缀
     * @param suffix        临时文件名后缀
     * @return 新建的临时文件路径
     * @throws IOException 创建目录或临时文件失败时抛出
     */
    static Path createTempFile(String configuredDir, String prefix, String suffix) throws IOException {
        Path directory = SfcStringUtils.hasText(configuredDir)
                ? Path.of(configuredDir.trim())
                : Path.of(System.getProperty("java.io.tmpdir"));
        Files.createDirectories(directory);
        return Files.createTempFile(directory, prefix, suffix);
    }

    /**
     * 静默删除临时文件；删除失败不影响主流程。
     *
     * @param path 临时文件路径，可为 null
     */
    static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件清理失败不覆盖主流程的错误或结果
        }
    }

    /**
     * 获取异常的非空消息文本。
     *
     * @param throwable 异常
     * @return 异常消息或异常类名
     */
    static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return SfcStringUtils.hasText(message) ? message : throwable.getClass().getSimpleName();
    }

    /**
     * 关闭时只刷新、不关闭底层流的输出流包装。
     */
    private static final class NonClosingOutputStream extends FilterOutputStream {

        /**
         * 构造不关闭底层流的输出包装。
         *
         * @param out 底层输出流
         */
        private NonClosingOutputStream(OutputStream out) {
            super(out);
        }

        /**
         * 仅刷新底层输出流，不关闭它。
         *
         * @throws IOException 刷新失败时抛出
         */
        @Override
        public void close() throws IOException {
            out.flush();
        }
    }
}

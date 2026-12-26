package com.sfc.ai.tool;

import com.sfc.ai.config.AiBase64Properties;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.exception.SfcJsonException;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Base64 直接转换工具集。
 *
 * <p>提供文本与网盘文件转 Base64 的工具，成功时直接返回 Base64/Data URL 正文及元数据；
 * 为避免模型上下文被大正文撑爆，直接返回受 {@code sfc.ai.base64.max-source-bytes} 限制，
 * 大内容应使用 {@link Base64SaveTools} 存盘或 HTTP 工具中的 Base64 文件引用。</p>
 */
public class Base64Tools {

    /** sfc-core 网盘文件客户端。 */
    private final SfcCoreFileClient fileClient;

    /** Base64 工具配置。 */
    private final AiBase64Properties properties;

    /**
     * 构造 Base64 直接转换工具集。
     *
     * @param fileClient sfc-core 网盘文件客户端
     * @param properties Base64 工具配置
     */
    public Base64Tools(SfcCoreFileClient fileClient, AiBase64Properties properties) {
        this.fileClient = fileClient;
        this.properties = properties;
    }

    /**
     * 将纯文本按 UTF-8 编码为 Base64 或 Data URL 并返回。
     *
     * @param text     要编码的文本，可为空字符串
     * @param dataUri  是否输出 Data URL 前缀，默认 false
     * @param mimeType 可选 MIME 类型；缺省为 text/plain;charset=UTF-8
     * @return 含 content、format、mimeType、sourceBytes、encodedChars 的结构化结果
     */
    @Tool(name = "base64_encode_text",
            description = "将纯文本按 UTF-8 编码为标准 Base64 文本并返回结构化结果（无换行；dataUri=true 时"
                    + "输出 data:<mimeType>;base64,<内容>）。适合把较小文本交给模型或其他工具使用；"
                    + "直接返回受源字节上限（默认 8 KiB）限制，超限会报错，大文本请改用 "
                    + "base64_save_text_to_file 或 HTTP 工具的 Base64 文件引用。")
    @SuppressWarnings("unused")
    public Map<String, Object> base64EncodeText(
            @ToolParam(description = "要编码的纯文本内容，可为空字符串；按 UTF-8 字节编码") String text,
            @ToolParam(description = "是否输出 Data URL 格式 data:<mimeType>;base64,<内容>，默认 false",
                    required = false) Boolean dataUri,
            @ToolParam(description = "可选 MIME 类型，如 text/plain 或 image/svg+xml；默认 "
                    + "text/plain;charset=UTF-8，不根据内容猜测", required = false) String mimeType) {
        if (text == null) {
            throw new SfcJsonException(400, "text 不能为空，若要编码空文本请传空字符串");
        }
        long maxSourceBytes = maxSourceBytes();
        byte[] source = text.getBytes(StandardCharsets.UTF_8);
        if (source.length > maxSourceBytes) {
            throw new SfcJsonException(413, "文本源字节数 " + source.length
                    + " 超过直接返回上限 " + maxSourceBytes + " 字节；大文本请改用 base64_save_text_to_file "
                    + "或 HTTP 工具的 Base64 文件引用");
        }
        Base64Support.EncodingOptions options = Base64Support.resolveOptions(dataUri, mimeType, true);
        String content = Base64Support.encodeToString(source, options);
        return baseResult(content, options, source.length);
    }

    /**
     * 从网盘读取原始文件字节并转换为 Base64 或 Data URL 后返回。
     *
     * @param disk     网盘类型，public 或 private
     * @param path     文件所在目录路径
     * @param name     文件名（不含目录）
     * @param dataUri  是否输出 Data URL 前缀，默认 false
     * @param mimeType 可选 MIME 类型；缺省为 application/octet-stream
     * @return 含 content、format、mimeType、sourceBytes、encodedChars、disk、path、name 的结构化结果
     */
    @Tool(name = "base64_encode_file",
            description = "读取网盘原始文件字节并转换为标准 Base64 文本返回结构化结果（无换行；"
                    + "dataUri=true 时输出 data:<mimeType>;base64,<内容>）。直接返回受源字节上限"
                    + "（默认 8 KiB）限制，超限会报错；大文件请改用 base64_save_file_to_file 或 HTTP 工具"
                    + "的 {{base64File:...}} 引用，避免大 Base64 正文进入模型上下文。")
    @SuppressWarnings("unused")
    public Map<String, Object> base64EncodeFile(
            @ToolParam(description = "网盘类型，'public' 表示公共网盘，'private' 表示当前用户的私人网盘") String disk,
            @ToolParam(description = "文件所在目录路径，以 '/' 开头和作为分隔符") String path,
            @ToolParam(description = "文件名（不含目录）") String name,
            @ToolParam(description = "是否输出 Data URL 格式 data:<mimeType>;base64,<内容>，默认 false",
                    required = false) Boolean dataUri,
            @ToolParam(description = "可选 MIME 类型，如 image/png；默认 application/octet-stream，"
                    + "不根据扩展名猜测", required = false) String mimeType) {
        long maxSourceBytes = maxSourceBytes();
        Base64ReferenceSupport.Context context = new Base64ReferenceSupport.Context(fileClient, Long.MAX_VALUE);
        Base64ReferenceSupport.ResolvedFile file = context.resolveAndReserve(disk, path, name);
        byte[] source = Base64ReferenceSupport.readSourceBytes(file, context, maxSourceBytes,
                "网盘源文件 " + file.fullPath() + " 超过直接返回上限 " + maxSourceBytes
                        + " 字节；请改用 base64_save_file_to_file 或 HTTP 工具的 Base64 文件引用");
        Base64Support.EncodingOptions options = Base64Support.resolveOptions(dataUri, mimeType, false);
        String content = Base64Support.encodeToString(source, options);
        Map<String, Object> result = baseResult(content, options, source.length);
        result.put("disk", file.disk());
        result.put("path", file.path());
        result.put("name", file.name());
        return result;
    }

    /**
     * 获取配置的直接返回源字节上限。
     *
     * @return 非负源字节上限
     */
    private long maxSourceBytes() {
        return Math.max(0L, properties.getMaxSourceBytes());
    }

    /**
     * 构造不区分来源的结构化返回结果。
     *
     * @param content     编码后的正文
     * @param options     编码选项
     * @param sourceBytes 源字节数
     * @return 结构化结果
     */
    private Map<String, Object> baseResult(String content, Base64Support.EncodingOptions options,
                                           long sourceBytes) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("format", options.format());
        result.put("mimeType", options.mimeType());
        result.put("sourceBytes", sourceBytes);
        result.put("encodedChars", (long) content.length());
        return result;
    }
}

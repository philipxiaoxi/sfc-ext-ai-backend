package com.sfc.ai.tool;

import com.sfc.ai.config.AiHttpProperties;
import com.sfc.cloud.exception.SfcRemoteApiException;
import com.sfc.cloud.model.SfcFileInfo;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import feign.Response;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.core.io.FileSystemResource;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Base64 正向编码并存盘的工具集。
 *
 * <p>文本或网盘原始文件在服务端编码为 Base64/Data URL 文本后写入目标网盘文件，只向模型返回
 * 保存位置和统计元数据，不返回 Base64 正文；源字节总量复用
 * {@code sfc.ai.http.upload-max-bytes}，编码先流式写入临时文件再上传 core，避免在 AI 服务中构造
 * 完整 Base64 字符串。</p>
 */
public class Base64SaveTools {

    /** 临时文件名前缀。 */
    private static final String TEMP_FILE_PREFIX = "sfc-ai-base64-";

    /** 临时文件名后缀。 */
    private static final String TEMP_FILE_SUFFIX = ".tmp";

    /** sfc-core 网盘文件客户端。 */
    private final SfcCoreFileClient fileClient;

    /** HTTP 工具配置，复用上传上限、超时与临时目录。 */
    private final AiHttpProperties httpProperties;

    /**
     * 构造 Base64 存盘工具集。
     *
     * @param fileClient     sfc-core 网盘文件客户端
     * @param httpProperties HTTP 工具配置
     */
    public Base64SaveTools(SfcCoreFileClient fileClient, AiHttpProperties httpProperties) {
        this.fileClient = fileClient;
        this.httpProperties = httpProperties;
    }

    /**
     * 将纯文本按 UTF-8 编码为 Base64/Data URL 文本并保存到网盘文件。
     *
     * @param text         要编码的纯文本内容
     * @param targetDisk   目标网盘类型，public 或 private
     * @param targetPath   目标目录路径
     * @param targetName   目标文件名（不含目录）
     * @param dataUri      是否保存带 Data URL 前缀的文本，默认 false
     * @param mimeType     可选 MIME 类型；缺省为 text/plain;charset=UTF-8
     * @param overwrite    目标已存在同名文件时是否覆盖，默认 false
     * @return 保存位置、格式、源/输出字节数及是否覆盖的元数据
     */
    @Tool(name = "base64_save_text_to_file",
            description = "将纯文本按 UTF-8 编码为标准 Base64 文本（dataUri=true 时带 data:<mimeType>;base64, 前缀）"
                    + "并写入目标网盘文件；不把 Base64 正文返回模型，只返回保存位置与字节数等元数据。"
                    + "适合生成较大的 Base64 文件；目标同名文件/目录默认拒绝覆盖（overwrite=false），"
                    + "父目录不存在会自动创建。")
    @SuppressWarnings("unused")
    public Map<String, Object> base64SaveTextToFile(
            @ToolParam(description = "要编码的纯文本内容，可为空字符串；按 UTF-8 字节编码") String text,
            @ToolParam(description = "目标网盘：'public' 表示公共网盘（写入需要管理员），'private' 表示当前用户的私人网盘")
            String targetDisk,
            @ToolParam(description = "目标目录路径，以 '/' 开头和作为分隔符；目录不存在会自动创建") String targetPath,
            @ToolParam(description = "目标文件名（不含目录），不会自动追加扩展名") String targetName,
            @ToolParam(description = "是否保存 Data URL 格式 data:<mimeType>;base64,<内容>，默认 false",
                    required = false) Boolean dataUri,
            @ToolParam(description = "可选 MIME 类型，如 text/plain；默认 text/plain;charset=UTF-8，不根据内容猜测",
                    required = false) String mimeType,
            @ToolParam(description = "目标已存在同名文件时是否覆盖，默认 false（返回 409 拒绝覆盖）",
                    required = false) Boolean overwrite) {
        if (text == null) {
            throw new SfcJsonException(400, "text 不能为空，若要保存空文本请传空字符串");
        }
        Base64Support.EncodingOptions options = Base64Support.resolveOptions(dataUri, mimeType, true);
        long targetUid = NetDiskToolUtils.resolveUidOrThrow(targetDisk);
        String normalizedTargetDisk = targetDisk.trim();
        NetDiskToolUtils.validateSingleFileName(targetName, "targetName");
        SfcFileInfo existing = NetDiskToolUtils.findEntry(fileClient, targetUid,
                normalizedTargetDisk, targetPath, targetName);
        boolean overwritten = checkTargetWritable(normalizedTargetDisk, targetPath, targetName, existing, overwrite);

        byte[] source = text.getBytes(StandardCharsets.UTF_8);
        long maxBytes = maxUploadBytes();
        if (source.length > maxBytes) {
            throw new SfcJsonException(413, "文本源字节数 " + source.length
                    + " 超过存盘上限 " + maxBytes + " 字节");
        }
        long deadlineNanos = deadlineNanos();
        Path tempFile = null;
        try {
            tempFile = Base64Support.createTempFile(httpProperties.getTempDir(), TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
            long sourceBytes;
            try (InputStream input = new ByteArrayInputStream(source);
                 OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(tempFile))) {
                writePrefix(fileOut, options);
                long[] total = {0L};
                Base64Support.writeBase64Stream(input, fileOut, length -> {
                    checkDeadline(deadlineNanos);
                    total[0] += length;
                    if (total[0] > maxBytes) {
                        throw new SfcJsonException(413, "编码结果对应的源字节数超过存盘上限 " + maxBytes + " 字节");
                    }
                });
                sourceBytes = total[0];
            }
            long outputBytes = Files.size(tempFile);
            checkDeadline(deadlineNanos);
            uploadTempFile(tempFile, targetUid, normalizedTargetDisk, targetPath, targetName);
            return saveResult(normalizedTargetDisk, targetPath, targetName, options,
                    sourceBytes, outputBytes, overwritten);
        } catch (IOException e) {
            throw new SfcJsonException(502, "写入 Base64 临时文件失败: " + Base64Support.messageOf(e));
        } finally {
            Base64Support.deleteQuietly(tempFile);
        }
    }

    /**
     * 读取网盘原始文件并编码为 Base64/Data URL 文本，保存到目标网盘文件。
     *
     * @param sourceDisk   来源网盘类型，public 或 private
     * @param sourcePath   来源文件所在目录路径
     * @param sourceName   来源文件名（不含目录）
     * @param targetDisk   目标网盘类型，public 或 private
     * @param targetPath   目标目录路径
     * @param targetName   目标文件名（不含目录）
     * @param dataUri      是否保存带 Data URL 前缀的文本，默认 false
     * @param mimeType     可选 MIME 类型；缺省为 application/octet-stream
     * @param overwrite    目标已存在同名文件时是否覆盖，默认 false
     * @return 保存位置、格式、源/输出字节数及是否覆盖的元数据
     */
    @Tool(name = "base64_save_file_to_file",
            description = "读取网盘原始文件，流式编码为标准 Base64 文本（dataUri=true 时带 "
                    + "data:<mimeType>;base64, 前缀）并写成目标网盘文件；不把大 Base64 正文返回模型，"
                    + "只返回保存位置与字节数等元数据。目标同名文件/目录默认拒绝覆盖（overwrite=false），"
                    + "且不允许把目标设为来源文件本身。")
    @SuppressWarnings("unused")
    public Map<String, Object> base64SaveFileToFile(
            @ToolParam(description = "来源网盘：'public' 表示公共网盘，'private' 表示当前用户的私人网盘") String sourceDisk,
            @ToolParam(description = "来源文件所在目录路径，以 '/' 开头和作为分隔符") String sourcePath,
            @ToolParam(description = "来源文件名（不含目录）") String sourceName,
            @ToolParam(description = "目标网盘：'public' 表示公共网盘（写入需要管理员），'private' 表示当前用户的私人网盘")
            String targetDisk,
            @ToolParam(description = "目标目录路径，以 '/' 开头和作为分隔符；目录不存在会自动创建") String targetPath,
            @ToolParam(description = "目标文件名（不含目录），不会自动追加扩展名") String targetName,
            @ToolParam(description = "是否保存 Data URL 格式 data:<mimeType>;base64,<内容>，默认 false",
                    required = false) Boolean dataUri,
            @ToolParam(description = "可选 MIME 类型，如 image/png；默认 application/octet-stream，"
                    + "不根据扩展名猜测", required = false) String mimeType,
            @ToolParam(description = "目标已存在同名文件时是否覆盖，默认 false（返回 409 拒绝覆盖）",
                    required = false) Boolean overwrite) {
        Base64Support.EncodingOptions options = Base64Support.resolveOptions(dataUri, mimeType, false);
        long sourceUid = NetDiskToolUtils.resolveUidOrThrow(sourceDisk);
        String normalizedSourceDisk = sourceDisk.trim();
        SfcFileInfo sourceInfo = NetDiskToolUtils.requireFile(fileClient, sourceUid,
                normalizedSourceDisk, sourcePath, sourceName);
        long targetUid = NetDiskToolUtils.resolveUidOrThrow(targetDisk);
        String normalizedTargetDisk = targetDisk.trim();
        NetDiskToolUtils.validateSingleFileName(targetName, "targetName");

        String sourceFullPath = SfcStringUtils.appendPath(sourcePath, sourceName);
        String targetFullPath = SfcStringUtils.appendPath(targetPath, targetName);
        if (sourceUid == targetUid && SfcStringUtils.isPathEqual(sourceFullPath, targetFullPath)) {
            throw new SfcJsonException(400, "目标文件不能与来源文件相同，即使 overwrite=true 也拒绝原地替换: "
                    + normalizedTargetDisk + ":" + targetFullPath);
        }
        SfcFileInfo existing = NetDiskToolUtils.findEntry(fileClient, targetUid,
                normalizedTargetDisk, targetPath, targetName);
        boolean overwritten = checkTargetWritable(normalizedTargetDisk, targetPath, targetName, existing, overwrite);

        long maxBytes = maxUploadBytes();
        Long expectedSizeValue = sourceInfo.getSize();
        long expectedSize = expectedSizeValue == null || expectedSizeValue < 0 ? -1L : expectedSizeValue;
        if (expectedSize >= 0 && expectedSize > maxBytes) {
            throw new SfcJsonException(413, "网盘源文件大小 " + expectedSize
                    + " 超过存盘上限 " + maxBytes + " 字节: " + normalizedSourceDisk + ":" + sourceFullPath);
        }
        long deadlineNanos = deadlineNanos();
        Path tempFile = null;
        try {
            tempFile = Base64Support.createTempFile(httpProperties.getTempDir(), TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
            long sourceBytes;
            try (Response response = fileClient.download(sourceUid, sourceFullPath)) {
                if (response.status() == 404) {
                    throw new SfcJsonException(404, "网盘源文件不存在: " + normalizedSourceDisk + ":" + sourceFullPath);
                }
                if (response.status() != 200) {
                    throw new SfcJsonException(502, "读取网盘源文件失败[HTTP " + response.status() + "]: "
                            + normalizedSourceDisk + ":" + sourceFullPath);
                }
                Response.Body body = response.body();
                try (InputStream input = body == null ? InputStream.nullInputStream() : body.asInputStream();
                     OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(tempFile))) {
                    writePrefix(fileOut, options);
                    long[] total = {0L};
                    Base64Support.writeBase64Stream(input, fileOut, length -> {
                        checkDeadline(deadlineNanos);
                        total[0] += length;
                        if (total[0] > maxBytes) {
                            throw new SfcJsonException(413, "网盘源文件超过存盘上限 " + maxBytes + " 字节: "
                                    + normalizedSourceDisk + ":" + sourceFullPath);
                        }
                    });
                    sourceBytes = total[0];
                }
                if (expectedSize >= 0 && sourceBytes != expectedSize) {
                    throw new SfcJsonException(502, "网盘源文件大小与元数据不一致: "
                            + normalizedSourceDisk + ":" + sourceFullPath);
                }
            }
            long outputBytes = Files.size(tempFile);
            checkDeadline(deadlineNanos);
            uploadTempFile(tempFile, targetUid, normalizedTargetDisk, targetPath, targetName);
            return saveResult(normalizedTargetDisk, targetPath, targetName, options,
                    sourceBytes, outputBytes, overwritten);
        } catch (IOException e) {
            throw new SfcJsonException(502, "读取或写入 Base64 流失败: " + Base64Support.messageOf(e));
        } finally {
            Base64Support.deleteQuietly(tempFile);
        }
    }

    /**
     * 校验目标条目是否可写，并返回本次是否会覆盖已有文件。
     *
     * @param targetDisk 规范化目标盘符
     * @param targetPath 目标目录
     * @param targetName 目标文件名
     * @param existing   已有条目，可为 null
     * @param overwrite  调用方是否允许覆盖
     * @return 覆盖写已有文件时返回 true
     */
    private boolean checkTargetWritable(String targetDisk, String targetPath, String targetName,
                                        SfcFileInfo existing, Boolean overwrite) {
        if (existing == null) {
            return false;
        }
        String fullPath = targetDisk + ":" + SfcStringUtils.appendPath(targetPath, targetName);
        if (!existing.isFile()) {
            throw new SfcJsonException(409, "目标位置已存在同名目录，不能覆盖: " + fullPath);
        }
        if (!Boolean.TRUE.equals(overwrite)) {
            throw new SfcJsonException(409, "目标文件已存在: " + fullPath
                    + "；如需覆盖请显式传 overwrite=true");
        }
        return true;
    }

    /**
     * 向临时文件写入可选的 Data URL 前缀。
     *
     * @param output  临时文件输出流
     * @param options 编码选项
     * @throws IOException 写入失败时抛出
     */
    private void writePrefix(OutputStream output, Base64Support.EncodingOptions options) throws IOException {
        if (!options.prefix().isEmpty()) {
            output.write(options.prefix().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * 把临时文件上传到 core 网盘。
     *
     * @param tempFile   临时文件路径
     * @param targetUid  目标用户 ID
     * @param targetDisk 目标盘符（用于错误提示）
     * @param targetPath 目标目录
     * @param targetName 目标文件名
     */
    private void uploadTempFile(Path tempFile, long targetUid, String targetDisk,
                                String targetPath, String targetName) {
        try {
            fileClient.upload(new FileSystemResource(tempFile), targetUid, targetPath, targetName, null)
                    .getDataOrThrow();
        } catch (SfcRemoteApiException e) {
            int status = e.getHttpStatus() >= 400 && e.getHttpStatus() < 600 ? e.getHttpStatus() : 502;
            String message = SfcStringUtils.hasText(e.getMsg()) ? e.getMsg() : Base64Support.messageOf(e);
            throw new SfcJsonException(status, "保存 Base64 文件失败(" + targetDisk + ":"
                    + SfcStringUtils.appendPath(targetPath, targetName) + "): " + message);
        } catch (SfcJsonException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SfcJsonException(502, "保存 Base64 文件失败(" + targetDisk + ":"
                    + SfcStringUtils.appendPath(targetPath, targetName) + "): "
                    + Base64Support.messageOf(e));
        }
    }

    /**
     * 构造存盘工具的结构化元数据结果。
     *
     * @param targetDisk  目标盘符
     * @param targetPath  目标目录
     * @param targetName  目标文件名
     * @param options     编码选项
     * @param sourceBytes 源字节数
     * @param outputBytes 输出文件字节数
     * @param overwritten 是否覆盖了已有文件
     * @return 元数据结果
     */
    private Map<String, Object> saveResult(String targetDisk, String targetPath, String targetName,
                                           Base64Support.EncodingOptions options, long sourceBytes,
                                           long outputBytes, boolean overwritten) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("saved", true);
        result.put("targetDisk", targetDisk);
        result.put("targetPath", targetPath);
        result.put("targetName", targetName);
        result.put("format", options.format());
        result.put("mimeType", options.mimeType());
        result.put("sourceBytes", sourceBytes);
        result.put("outputBytes", outputBytes);
        result.put("overwritten", overwritten);
        return result;
    }

    /**
     * 获取配置的存盘源字节上限。
     *
     * @return 非负字节上限
     */
    private long maxUploadBytes() {
        return Math.max(0L, httpProperties.getUploadMaxBytes());
    }

    /**
     * 计算本次编码与上传共用的截止时间。
     *
     * @return {@link System#nanoTime()} 口径的截止时间
     */
    private long deadlineNanos() {
        Duration timeout = httpProperties.getUploadTimeout();
        long timeoutMillis = timeout == null ? 900_000L : Math.max(1L, timeout.toMillis());
        return System.nanoTime() + timeoutMillis * 1_000_000L;
    }

    /**
     * 检查是否已超过本次存盘操作的总时间预算。
     *
     * @param deadlineNanos 截止时间
     * @throws SfcJsonException 超时时抛出
     */
    private void checkDeadline(long deadlineNanos) {
        if (System.nanoTime() - deadlineNanos > 0L) {
            throw new SfcJsonException(504, "Base64 存盘操作超过 upload-timeout 时间预算");
        }
    }
}

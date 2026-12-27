package com.sfc.ai.service.impl;

import com.sfc.ai.constant.MediaAttachmentSource;
import com.sfc.ai.constant.MediaModality;
import com.sfc.ai.constant.NetdiskType;
import com.sfc.ai.config.AiAttachmentProperties;
import com.sfc.ai.core.media.MediaInputPolicy;
import com.sfc.ai.core.media.MediaInputPolicyRegistry;
import com.sfc.ai.core.media.MediaTurnBudget;
import com.sfc.ai.model.media.MediaAttachmentRef;
import com.sfc.ai.model.media.MediaAttachmentVo;
import com.sfc.ai.model.po.AiAttachment;
import com.sfc.ai.model.po.AiConversation;
import com.sfc.ai.repo.AiAttachmentRepo;
import com.sfc.ai.repo.AiConversationRepo;
import com.sfc.ai.service.AiAttachmentService;
import com.sfc.ai.service.AiAttachmentStorageRegistrar;
import com.sfc.ai.tool.NetDiskToolUtils;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import com.sfc.cloud.exception.SfcRemoteApiException;
import com.sfc.cloud.model.SfcFileInfo;
import com.sfc.cloud.remote.client.SfcCoreAttachStorageClient;
import com.sfc.cloud.remote.client.SfcCoreFileClient;
import com.sfc.common.constant.SfcCommonError;
import com.sfc.common.constant.SfcUserConstants;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.UserPrincipal;
import com.sfc.common.model.json.SfcJsonResult;
import com.sfc.common.utils.SfcStringUtils;
import com.sfc.ai.identity.SfcCurrentUserSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * AI 对话附件服务实现。
 *
 * <p>文件本体统一保存在 core AttachStorage；AI 服务只维护附件元数据、归属关系与读取权限。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class AiAttachmentServiceImpl implements AiAttachmentService {

    /** 附件元数据仓库。 */
    private final AiAttachmentRepo attachmentRepo;

    /** 会话目录仓库，用于读取附件时校验会话归属。 */
    private final AiConversationRepo conversationRepo;

    /** 附件配置。 */
    private final AiAttachmentProperties properties;

    /** 媒体输入策略注册表。 */
    private final MediaInputPolicyRegistry policyRegistry;

    /** AI 附件存储域注册器。 */
    private final AiAttachmentStorageRegistrar storageRegistrar;

    /** core 网盘文件客户端。 */
    private final SfcCoreFileClient fileClient;

    /** core AttachStorage 远程客户端。 */
    private final SfcCoreAttachStorageClient attachStorageClient;

    @Override
    public MediaAttachmentVo uploadImage(MultipartFile file, Long uid) {
        if (uid == null) {
            throw new SfcJsonException(401, "请先登录后上传附件");
        }
        if (file == null) {
            throw new SfcJsonException(400, "上传文件不能为空");
        }
        MediaModality modality = MediaModality.IMAGE;
        MediaInputPolicy policy = policyRegistry.require(modality);
        long size = file.getSize();
        if (size > policy.maxSingleBytes()) {
            throw new SfcJsonException(413, "单个" + modality.getDisplayName() + "超过大小上限 "
                    + policy.maxSingleBytes() + " 字节");
        }
        if (size == 0) {
            throw new SfcJsonException(400, "上传附件不能为空文件");
        }
        Resource resource = file.getResource();
        String mimeType;
        try {
            mimeType = policy.detectMimeType(resource);
        } catch (IOException e) {
            throw new SfcJsonException(500, "读取上传附件失败: " + e.getMessage());
        }
        if (mimeType == null) {
            throw new SfcJsonException(400, "仅支持 JPEG、PNG、WebP、GIF 图片");
        }
        String originalName = sanitizeFileName(file.getOriginalFilename(), mimeType);
        AiAttachment attachment = storeAttachment(resource, originalName, mimeType, modality, uid,
                null, MediaAttachmentSource.UPLOAD);
        return MediaAttachmentVo.from(attachment);
    }

    @Override
    @Transactional
    public List<AiAttachment> resolveForTurn(List<MediaAttachmentRef> refs, String conversationId,
                                             UserPrincipal user, MediaTurnBudget budget) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        Long currentUid = requireLoginUid(user);
        List<AiAttachment> result = new ArrayList<>(refs.size());
        for (MediaAttachmentRef ref : refs) {
            if (ref == null) {
                throw new SfcJsonException(400, "附件引用不能为空");
            }
            MediaModality modality = MediaModality.fromValue(ref.getModality());
            MediaInputPolicy policy = policyRegistry.require(modality);
            MediaAttachmentSource source = MediaAttachmentSource.fromValue(ref.getSource());
            if (source == MediaAttachmentSource.UPLOAD) {
                result.add(bindUploadedAttachment(ref, modality, conversationId, currentUid, budget));
            } else {
                result.add(importNetdiskInternal(conversationId, user, budget, policy, modality,
                        ref.getDisk(), ref.getPath(), ref.getName()));
            }
        }
        return result;
    }

    @Override
    @Transactional
    public AiAttachment importNetdiskImage(String conversationId, UserPrincipal user, MediaTurnBudget budget,
                                           String disk, String path, String name) {
        if (!SfcStringUtils.hasText(conversationId)) {
            throw new SfcJsonException(400, "会话 ID 不能为空");
        }
        MediaModality modality = MediaModality.IMAGE;
        return importNetdiskInternal(conversationId, user, budget, policyRegistry.require(modality),
                modality, disk, path, name);
    }

    @Override
    public List<AiAttachment> listByConversationId(String conversationId) {
        if (!SfcStringUtils.hasText(conversationId)) {
            return List.of();
        }
        return attachmentRepo.findByConversationId(conversationId);
    }

    @Override
    public AiAttachment requireReadableAttachment(String attachmentKey) {
        if (!SfcStringUtils.hasText(attachmentKey)) {
            throw new SfcJsonException(400, "附件 ID 不能为空");
        }
        AiAttachment attachment = requireAttachment(attachmentKey);
        if (!SfcStringUtils.hasText(attachment.getConversationId())) {
            Long currentUid = SfcCurrentUserSupport.getCurrentUid();
            if (currentUid == null || !Objects.equals(currentUid, attachment.getUid())) {
                throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
            }
            return attachment;
        }
        AiConversation conversation = conversationRepo.findByConversationId(attachment.getConversationId())
                .orElseThrow(() -> new SfcJsonException(404, "附件所属会话不存在"));
        Long ownerUid = conversation.getUid();
        if (ownerUid != null) {
            SfcUIDValidator.validateWithException(ownerUid, true);
        } else {
            Long currentUid = SfcCurrentUserSupport.getCurrentUid();
            if (currentUid != null && !SfcCurrentUserSupport.currentIsAdmin()) {
                throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
            }
        }
        return attachment;
    }

    @Override
    public AiAttachment requireAttachment(String attachmentKey) {
        return attachmentRepo.findByAttachmentKey(attachmentKey)
                .orElseThrow(() -> new SfcJsonException(404, "附件不存在或已被清理"));
    }

    @Override
    public byte[] readBytes(AiAttachment attachment) {
        if (attachment == null) {
            throw new SfcJsonException(404, "附件不存在");
        }
        String domain = SfcStringUtils.hasText(attachment.getStorageDomain())
                ? attachment.getStorageDomain() : properties.getStorageDomain();
        storageRegistrar.ensureRegistered(domain);
        try (InputStream input = attachStorageClient.download(domain, attachment.getStoragePath()).getInputStream()) {
            return input.readAllBytes();
        } catch (IOException e) {
            SfcRemoteApiException remote = NetDiskToolUtils.findRemoteApiException(e);
            if (remote != null && remote.isNotFound()) {
                throw new SfcJsonException(404, "附件文件不存在或已被清理");
            }
            if (remote != null) {
                throw new SfcJsonException(502, "读取附件失败[" + remote.getHttpStatus() + "]");
            }
            throw new SfcJsonException(502, "读取附件失败: " + e.getMessage());
        }
    }

    /**
     * 将已上传的附件绑定到当前会话并计入本轮预算。
     */
    private AiAttachment bindUploadedAttachment(MediaAttachmentRef ref, MediaModality modality,
                                                String conversationId,
                                                Long currentUid, MediaTurnBudget budget) {
        if (!SfcStringUtils.hasText(ref.getAttachmentId())) {
            throw new SfcJsonException(400, "附件 ID 不能为空");
        }
        if (!SfcStringUtils.hasText(conversationId)) {
            throw new SfcJsonException(400, "会话 ID 不能为空");
        }
        AiAttachment attachment = attachmentRepo.findByAttachmentKeyForUpdate(ref.getAttachmentId())
                .orElseThrow(() -> new SfcJsonException(404, "附件不存在或已被清理"));
        if (!Objects.equals(currentUid, attachment.getUid())) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }
        if (!modality.getValue().equalsIgnoreCase(attachment.getModality())) {
            throw new SfcJsonException(400, "附件类型与引用模态不一致");
        }
        String boundConversation = attachment.getConversationId();
        if (SfcStringUtils.hasText(boundConversation) && !boundConversation.equals(conversationId)) {
            throw new SfcJsonException(400, "附件已属于其他会话，请重新上传");
        }
        budget.reserve(modality, attachment.getSizeBytes() == null ? 0L : attachment.getSizeBytes());
        if (!SfcStringUtils.hasText(boundConversation)) {
            attachment.setConversationId(conversationId);
            attachment = attachmentRepo.save(attachment);
        }
        return attachment;
    }

    /**
     * 将网盘图片复制到 AttachStorage，并在成功后创建绑定当前会话的附件记录。
     */
    private AiAttachment importNetdiskInternal(String conversationId, UserPrincipal user, MediaTurnBudget budget,
                                               MediaInputPolicy policy, MediaModality modality,
                                               String disk, String path, String name) {
        Long currentUid = requireLoginUid(user);
        NetdiskType diskType = NetdiskType.findByValue(disk == null ? null : disk.trim())
                .orElseThrow(() -> new SfcJsonException(400, "disk 参数必须为 'public' 或 'private'"));
        long targetUid = switch (diskType) {
            case PUBLIC -> SfcUserConstants.PUBLIC_USER_ID;
            case PRIVATE -> currentUid;
        };
        SfcFileInfo info = NetDiskToolUtils.requireFile(fileClient, targetUid, diskType.getValue(), path, name);
        long declaredSize = info.getSize() == null ? 0L : info.getSize();
        budget.assertCanReserve(modality, declaredSize);
        if (declaredSize > policy.maxSingleBytes()) {
            throw new SfcJsonException(413, "单个" + modality.getDisplayName() + "超过大小上限 "
                    + policy.maxSingleBytes() + " 字节");
        }
        String fullPath = SfcStringUtils.appendPath(path, name);
        byte[] bytes = downloadNetdiskBytes(targetUid, fullPath, policy.maxSingleBytes());
        if (bytes.length == 0) {
            throw new SfcJsonException(400, "网盘文件为空: " + fullPath);
        }
        if (bytes.length > policy.maxSingleBytes()) {
            throw new SfcJsonException(413, "单个" + modality.getDisplayName() + "超过大小上限 "
                    + policy.maxSingleBytes() + " 字节");
        }
        String mimeType;
        try {
            mimeType = policy.detectMimeType(new ByteArrayResource(bytes));
        } catch (IOException e) {
            throw new SfcJsonException(502, "读取网盘文件失败: " + fullPath + " " + e.getMessage());
        }
        if (mimeType == null) {
            throw new SfcJsonException(400, "该网盘文件不是受支持的图片格式（仅支持 JPEG、PNG、WebP、GIF）");
        }
        // 以实际读取字节数重新占用预算，防止元数据大小失真绕过限额。
        if (bytes.length != declaredSize) {
            budget.assertCanReserve(modality, bytes.length);
        }
        budget.reserve(modality, bytes.length);
        String originalName = sanitizeFileName(name, mimeType);
        return storeAttachment(new ByteArrayResource(bytes), originalName, mimeType, modality, currentUid,
                conversationId, MediaAttachmentSource.NETDISK);
    }

    /**
     * 将附件资源流式保存到 core AttachStorage 并写入附件元数据。
     *
     * <p>资源内容直接作为 multipart 文件部件发送，不在本服务内汇总为完整字节数组。</p>
     *
     * @param file         附件文件资源，须在上传调用期间可读
     * @param originalName 经清理后的附件原始文件名
     * @param mimeType     根据内容识别出的 MIME 类型
     * @param modality     附件模态
     * @param uid          附件所属用户 ID
     * @param conversationId 附件所属会话 ID；未绑定会话时为 null
     * @param sourceType   附件来源类型
     * @return 已保存的附件元数据
     */
    private AiAttachment storeAttachment(Resource file, String originalName, String mimeType,
                                         MediaModality modality, Long uid, String conversationId,
                                         MediaAttachmentSource sourceType) {
        String key = UUID.randomUUID().toString();
        String storagePath = "objects/" + key;
        String domain = properties.getStorageDomain();
        storageRegistrar.ensureRegistered(domain);
        try {
            SfcJsonResult<Long> uploadResult = attachStorageClient.upload(domain, storagePath, file, originalName);
            Long storedBytes = uploadResult.getDataOrThrow();
            if (storedBytes == null) {
                throw new SfcJsonException(502, "core 附属存储上传接口未返回保存字节数");
            }
            AiAttachment attachment = new AiAttachment();
            attachment.setAttachmentKey(key);
            attachment.setUid(uid);
            attachment.setConversationId(conversationId);
            attachment.setModality(modality.getValue());
            attachment.setMimeType(mimeType);
            attachment.setOriginalName(originalName);
            attachment.setSizeBytes(storedBytes);
            attachment.setStorageDomain(domain);
            attachment.setStoragePath(storagePath);
            attachment.setSourceType(sourceType);
            return attachmentRepo.save(attachment);
        } catch (RuntimeException e) {
            try {
                attachStorageClient.delete(domain, storagePath).requireSuccess();
            } catch (Exception cleanupError) {
                log.warn("回滚 AttachStorage 附件失败 key={} path={}", key, storagePath, cleanupError);
            }
            throw e;
        }
    }

    /**
     * 以有界方式下载网盘文件。
     */
    private byte[] downloadNetdiskBytes(long uid, String fullPath, long maxBytes) {
        try (InputStream input = fileClient.download(uid, fullPath).getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new SfcJsonException(413, "图片大小超过上限 " + maxBytes + " 字节");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (IOException e) {
            SfcRemoteApiException remote = NetDiskToolUtils.findRemoteApiException(e);
            if (remote != null && remote.isNotFound()) {
                throw new SfcJsonException(404, "网盘文件不存在: " + fullPath);
            }
            if (remote != null) {
                throw new SfcJsonException(502,
                        "读取网盘文件失败[" + remote.getHttpStatus() + "]: " + fullPath);
            }
            throw new SfcJsonException(502, "读取网盘文件失败: " + fullPath + " " + e.getMessage());
        }
    }

    /**
     * 获取已登录用户 ID。
     */
    private Long requireLoginUid(UserPrincipal user) {
        if (user == null || user.getId() == null) {
            throw new SfcJsonException(401, "请先登录后使用图片附件");
        }
        return user.getId();
    }

    /**
     * 清理文件名中的路径与控制字符，并生成受大小限制的展示名称。
     */
    private String sanitizeFileName(String originalName, String mimeType) {
        String name = originalName == null ? "" : originalName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty()) {
            name = "image." + extensionForMime(mimeType);
        }
        if (name.length() > 180) {
            int dot = name.lastIndexOf('.');
            String extension = dot >= 0 && name.length() - dot <= 16 ? name.substring(dot) : "";
            name = name.substring(0, Math.min(180 - extension.length(), name.length())) + extension;
        }
        return name;
    }

    /**
     * 将图片 MIME 类型映射为文件扩展名。
     */
    private String extensionForMime(String mimeType) {
        return switch (mimeType.toLowerCase(Locale.ROOT)) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            default -> "img";
        };
    }
}

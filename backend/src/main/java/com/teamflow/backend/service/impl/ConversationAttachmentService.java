package com.teamflow.backend.service.impl;

import com.teamflow.backend.common.auth.CurrentUserContext;
import com.teamflow.backend.common.exception.BusinessException;
import com.teamflow.backend.common.exception.ErrorCode;
import com.teamflow.backend.entity.Conversation;
import com.teamflow.backend.entity.ConversationAttachment;
import com.teamflow.backend.entity.ConversationMember;
import com.teamflow.backend.entity.TeamMember;
import com.teamflow.backend.mapper.ConversationAttachmentMapper;
import com.teamflow.backend.mapper.ConversationMapper;
import com.teamflow.backend.mapper.ConversationMemberMapper;
import com.teamflow.backend.mapper.RecruitmentMapper;
import com.teamflow.backend.mapper.TeamMemberMapper;
import com.teamflow.backend.mapper.UserBlockMapper;
import com.teamflow.backend.service.AttachmentStorage;
import com.teamflow.backend.vo.AttachmentUploadResult;
import com.teamflow.backend.vo.ConversationAttachmentVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Service
public class ConversationAttachmentService {
    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final int MAX_NAME_LENGTH = 255;

    private final ConversationAttachmentMapper attachmentMapper;
    private final ConversationMapper conversationMapper;
    private final ConversationMemberMapper conversationMemberMapper;
    private final RecruitmentMapper recruitmentMapper;
    private final TeamMemberMapper teamMemberMapper;
    private final UserBlockMapper userBlockMapper;
    private final AttachmentStorage storage;

    public ConversationAttachmentService(ConversationAttachmentMapper attachmentMapper,
                                         ConversationMapper conversationMapper,
                                         ConversationMemberMapper conversationMemberMapper,
                                         RecruitmentMapper recruitmentMapper,
                                         TeamMemberMapper teamMemberMapper,
                                         UserBlockMapper userBlockMapper,
                                         AttachmentStorage storage) {
        this.attachmentMapper = attachmentMapper;
        this.conversationMapper = conversationMapper;
        this.conversationMemberMapper = conversationMemberMapper;
        this.recruitmentMapper = recruitmentMapper;
        this.teamMemberMapper = teamMemberMapper;
        this.userBlockMapper = userBlockMapper;
        this.storage = storage;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AttachmentUploadResult upload(Long conversationId, String clientUploadId, MultipartFile file) {
        Long userId = CurrentUserContext.require();
        Conversation conversation = lockConversationForUpload(conversationId, userId);
        validateUploadKey(clientUploadId);
        if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "image must be between 1 byte and 10 MiB");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "image could not be read");
        }
        if (bytes.length == 0 || bytes.length > MAX_FILE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "image must be between 1 byte and 10 MiB");
        }

        ImageMetadataInspector.ImageMetadata image = ImageMetadataInspector.inspect(bytes);
        verifyDecodable(bytes, image);
        String digest = sha256(bytes);
        ConversationAttachment existing = attachmentMapper.selectByUploadKey(
                conversationId, userId, clientUploadId);
        if (existing != null) {
            return existingUpload(existing, digest);
        }

        String storageKey;
        try {
            storageKey = storage.store(bytes);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "image could not be stored");
        }
        cleanupStorageOnRollback(storageKey);

        ConversationAttachment attachment = new ConversationAttachment();
        attachment.setConversationId(conversation.getId());
        attachment.setUploaderId(userId);
        attachment.setClientUploadId(clientUploadId);
        attachment.setOriginalName(safeOriginalName(file.getOriginalFilename()));
        attachment.setStorageKey(storageKey);
        attachment.setContentType(image.contentType());
        attachment.setSha256(digest);
        attachment.setSizeBytes((long) bytes.length);
        attachment.setWidth(image.width());
        attachment.setHeight(image.height());
        attachment.setStatus("UPLOADED");
        try {
            attachmentMapper.insert(attachment);
            return new AttachmentUploadResult(toView(attachment), true);
        } catch (DuplicateKeyException exception) {
            deleteQuietly(storageKey);
            existing = attachmentMapper.selectByUploadKey(conversationId, userId, clientUploadId);
            if (existing != null) {
                return existingUpload(existing, digest);
            }
            throw new BusinessException(ErrorCode.CONFLICT, "attachment upload could not be created");
        } catch (RuntimeException exception) {
            deleteQuietly(storageKey);
            throw exception;
        }
    }

    @Transactional(readOnly = true)
    public AttachmentContent readAttached(Long attachmentId) {
        CurrentUserContext.require();
        ConversationAttachment attachment = attachmentMapper.selectAttached(attachmentId);
        if (attachment == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "attachment not found");
        }
        requireReadableMembership(attachment.getConversationId(), CurrentUserContext.require());
        try {
            return new AttachmentContent(storage.read(attachment.getStorageKey()),
                    attachment.getContentType(), attachment.getOriginalName());
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "attachment content not found");
        }
    }

    private Conversation lockConversationForUpload(Long conversationId, Long userId) {
        Conversation current = conversationMapper.selectConversation(conversationId);
        if (current == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "conversation not found");
        }
        if ("TEAM".equals(current.getType())
                && recruitmentMapper.selectForUpdate(current.getRecruitmentId()) == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "team conversation not found");
        }
        Conversation conversation = conversationMapper.selectForUpdate(conversationId);
        if (conversation == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "conversation not found");
        }
        requireActiveMembership(conversation, userId, true);
        if (!"ACTIVE".equals(conversation.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "conversation is read-only");
        }
        if ("DIRECT".equals(conversation.getType())) {
            Long otherUserId = conversation.getDirectUserLowId().equals(userId)
                    ? conversation.getDirectUserHighId() : conversation.getDirectUserLowId();
            if (userBlockMapper.countBetween(userId, otherUserId) > 0) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "private conversation is blocked");
            }
        }
        return conversation;
    }

    private void requireReadableMembership(Long conversationId, Long userId) {
        Conversation conversation = conversationMapper.selectConversation(conversationId);
        if (conversation == null) {
            throw new BusinessException(ErrorCode.DATA_NOT_FOUND, "conversation not found");
        }
        requireActiveMembership(conversation, userId, false);
    }

    private void requireActiveMembership(Conversation conversation, Long userId, boolean forUpdate) {
        ConversationMember member = forUpdate
                ? conversationMemberMapper.selectForUpdate(conversation.getId(), userId)
                : conversationMemberMapper.select(conversation.getId(), userId);
        if (member == null || !"ACTIVE".equals(member.getStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "only active conversation members can access attachments");
        }
        if ("TEAM".equals(conversation.getType())) {
            TeamMember teamMember = teamMemberMapper.selectByRecruitmentAndUser(
                    conversation.getRecruitmentId(), userId);
            if (teamMember == null || !"ACTIVE".equals(teamMember.getStatus())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "only active team members can access attachments");
            }
        }
    }

    private AttachmentUploadResult existingUpload(ConversationAttachment existing, String digest) {
        if ("EXPIRED".equals(existing.getStatus()) || !digest.equals(existing.getSha256())) {
            throw new BusinessException(ErrorCode.CONFLICT, "clientUploadId is already used by another upload");
        }
        return new AttachmentUploadResult(toView(existing), false);
    }

    private void cleanupStorageOnRollback(String storageKey) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    deleteQuietly(storageKey);
                }
            }
        });
    }

    private void validateUploadKey(String clientUploadId) {
        if (clientUploadId == null || !clientUploadId.matches(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "clientUploadId must be a UUID");
        }
    }

    private String safeOriginalName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "image";
        }
        String safe = filename.replace('\\', '/');
        safe = safe.substring(safe.lastIndexOf('/') + 1)
                .replaceAll("[\\p{Cntrl}]", "_")
                .trim();
        if (safe.isEmpty()) {
            return "image";
        }
        int codePoints = safe.codePointCount(0, safe.length());
        return codePoints <= MAX_NAME_LENGTH
                ? safe
                : safe.substring(0, safe.offsetByCodePoints(0, MAX_NAME_LENGTH));
    }

    private void verifyDecodable(byte[] bytes, ImageMetadataInspector.ImageMetadata metadata) {
        if ("image/webp".equals(metadata.contentType())) {
            return;
        }
        try (ByteArrayInputStream input = new ByteArrayInputStream(bytes)) {
            BufferedImage decoded = ImageIO.read(input);
            if (decoded == null || decoded.getWidth() != metadata.width() || decoded.getHeight() != metadata.height()) {
                throw new BusinessException(ErrorCode.INVALID_REQUEST, "image data is invalid");
            }
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "image data is invalid");
        }
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private ConversationAttachmentVO toView(ConversationAttachment attachment) {
        return new ConversationAttachmentVO(
                attachment.getId(), attachment.getConversationId(), attachment.getUploaderId(),
                attachment.getOriginalName(), attachment.getContentType(), attachment.getSizeBytes(),
                attachment.getWidth(), attachment.getHeight(), attachment.getStatus(), attachment.getCreatedAt());
    }

    private void deleteQuietly(String storageKey) {
        try {
            storage.delete(storageKey);
        } catch (IOException ignored) {
            // Scheduled cleanup retries expired or otherwise abandoned objects.
        }
    }

    public record AttachmentContent(byte[] bytes, String contentType, String originalName) {
    }
}

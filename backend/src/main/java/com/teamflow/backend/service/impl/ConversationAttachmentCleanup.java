package com.teamflow.backend.service.impl;

import com.teamflow.backend.entity.ConversationAttachment;
import com.teamflow.backend.mapper.ConversationAttachmentMapper;
import com.teamflow.backend.service.AttachmentStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class ConversationAttachmentCleanup {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversationAttachmentCleanup.class);
    private static final int BATCH_SIZE = 100;
    private final ConversationAttachmentMapper attachmentMapper;
    private final AttachmentStorage storage;

    public ConversationAttachmentCleanup(ConversationAttachmentMapper attachmentMapper,
                                         AttachmentStorage storage) {
        this.attachmentMapper = attachmentMapper;
        this.storage = storage;
    }

    @Scheduled(fixedDelayString = "${teamflow.attachments.cleanup-interval-ms:3600000}")
    @Transactional
    public void expireAbandonedUploads() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<ConversationAttachment> expired = attachmentMapper.selectExpiredUploads(cutoff, BATCH_SIZE);
        if (expired.isEmpty()) {
            return;
        }
        List<String> storageKeys = expired.stream()
                .filter(attachment -> "EXPIRED".equals(attachment.getStatus())
                        || attachmentMapper.markExpired(attachment.getId()) == 1)
                .map(ConversationAttachment::getStorageKey)
                .toList();
        if (storageKeys.isEmpty()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storageKeys.forEach(ConversationAttachmentCleanup.this::deleteQuietly);
            }
        });
    }

    private void deleteQuietly(String storageKey) {
        try {
            storage.delete(storageKey);
        } catch (IOException exception) {
            LOGGER.warn("Unable to remove expired conversation attachment object", exception);
        }
    }
}

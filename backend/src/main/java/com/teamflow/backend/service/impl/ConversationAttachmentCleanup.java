package com.teamflow.backend.service.impl;

import com.teamflow.backend.entity.ConversationAttachment;
import com.teamflow.backend.mapper.ConversationAttachmentMapper;
import com.teamflow.backend.service.AttachmentStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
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
    private final TransactionTemplate deletionTransaction;

    public ConversationAttachmentCleanup(ConversationAttachmentMapper attachmentMapper,
                                         AttachmentStorage storage,
                                         PlatformTransactionManager transactionManager) {
        this.attachmentMapper = attachmentMapper;
        this.storage = storage;
        this.deletionTransaction = new TransactionTemplate(transactionManager);
        this.deletionTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${teamflow.attachments.cleanup-interval-ms:3600000}")
    @Transactional
    public void expireAbandonedUploads() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<ConversationAttachment> expired = attachmentMapper.selectExpiredUploads(cutoff, BATCH_SIZE);
        if (expired.isEmpty()) {
            return;
        }
        List<ConversationAttachment> deletions = expired.stream()
                .filter(attachment -> "EXPIRED".equals(attachment.getStatus())
                        || attachmentMapper.markExpired(attachment.getId()) == 1)
                .toList();
        if (deletions.isEmpty()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deletions.forEach(ConversationAttachmentCleanup.this::deleteQuietly);
            }
        });
    }

    private void deleteQuietly(ConversationAttachment attachment) {
        try {
            storage.delete(attachment.getStorageKey());
            // afterCommit still has the old transaction bound; acknowledge in a new transaction.
            deletionTransaction.executeWithoutResult(status -> attachmentMapper.markObjectDeleted(attachment.getId()));
        } catch (IOException | RuntimeException exception) {
            LOGGER.warn("Unable to remove expired conversation attachment object", exception);
        }
    }
}

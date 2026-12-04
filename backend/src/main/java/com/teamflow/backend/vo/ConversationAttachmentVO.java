package com.teamflow.backend.vo;

import java.time.LocalDateTime;

public record ConversationAttachmentVO(
        Long id,
        Long conversationId,
        Long uploaderId,
        String originalName,
        String contentType,
        Long sizeBytes,
        Integer width,
        Integer height,
        String status,
        LocalDateTime createdAt
) {
}

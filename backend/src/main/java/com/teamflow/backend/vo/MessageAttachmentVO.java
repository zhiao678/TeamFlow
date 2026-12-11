package com.teamflow.backend.vo;

public record MessageAttachmentVO(
        Long id,
        String originalName,
        String contentType,
        Long sizeBytes,
        Integer width,
        Integer height,
        String contentUrl
) {
}

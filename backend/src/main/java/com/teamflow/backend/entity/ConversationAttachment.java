package com.teamflow.backend.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("conversation_attachment")
public class ConversationAttachment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long conversationId;
    private Long uploaderId;
    private String clientUploadId;
    private String originalName;
    private String storageKey;
    private String contentType;
    private String sha256;
    private Long sizeBytes;
    private Integer width;
    private Integer height;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime attachedAt;
    private LocalDateTime objectDeletedAt;
}

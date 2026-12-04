package com.teamflow.backend.controller;

import com.teamflow.backend.common.result.Result;
import com.teamflow.backend.service.impl.ConversationAttachmentService;
import com.teamflow.backend.service.impl.ConversationAttachmentService.AttachmentContent;
import com.teamflow.backend.vo.AttachmentUploadResult;
import com.teamflow.backend.vo.ConversationAttachmentVO;
import jakarta.validation.constraints.Positive;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

@Validated
@RestController
public class ConversationAttachmentController {
    private final ConversationAttachmentService attachmentService;

    public ConversationAttachmentController(ConversationAttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    @PostMapping(value = "/api/conversations/{conversationId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<ConversationAttachmentVO>> upload(
            @PathVariable @Positive Long conversationId,
            @RequestParam("clientUploadId") String clientUploadId,
            @RequestParam("file") MultipartFile file
    ) {
        AttachmentUploadResult result = attachmentService.upload(conversationId, clientUploadId, file);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(Result.success(result.attachment()));
    }

    @GetMapping("/api/conversation-attachments/{attachmentId}/content")
    public ResponseEntity<ByteArrayResource> content(@PathVariable @Positive Long attachmentId) {
        AttachmentContent attachment = attachmentService.readAttached(attachmentId);
        String safeName = attachment.originalName().replaceAll("[\\p{Cntrl}]", "_");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(attachment.contentType()));
        headers.setContentDisposition(ContentDisposition.inline()
                .filename(safeName, StandardCharsets.UTF_8)
                .build());
        headers.setCacheControl(CacheControl.noStore().cachePrivate());
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(new ByteArrayResource(attachment.bytes()), headers, HttpStatus.OK);
    }
}

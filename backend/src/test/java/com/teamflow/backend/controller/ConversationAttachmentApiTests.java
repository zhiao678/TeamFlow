package com.teamflow.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("recruitment-test")
@Transactional
class ConversationAttachmentApiTests {
    private static final byte[] ONE_PIXEL_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    private static final byte[] NOT_AN_IMAGE = "not-an-image".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private static final Path STORAGE_ROOT = createStorageRoot();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlSessionTemplate sqlSessionTemplate;

    @DynamicPropertySource
    static void attachmentProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:teamflow_attachment_api_test;"
                + "MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1");
        registry.add("teamflow.attachments.local-root", STORAGE_ROOT::toString);
        registry.add("teamflow.attachments.cleanup-interval-ms", () -> "3600000");
    }

    @Test
    void uploadsImageIdempotentlyAndRejectsInvalidContentForSameKey() throws Exception {
        Account owner = register("attachment-owner", "Attachment Owner");
        Account member = register("attachment-member", "Attachment Member");
        long conversationId = createPrivateConversation(owner, member);
        String uploadId = UUID.randomUUID().toString();

        String first = mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", uploadId)
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id", notNullValue()))
                .andExpect(jsonPath("$.data.contentType").value("image/png"))
                .andExpect(jsonPath("$.data.width").value(1))
                .andExpect(jsonPath("$.data.height").value(1))
                .andExpect(jsonPath("$.data.status").value("UPLOADED"))
                .andReturn().getResponse().getContentAsString();
        long attachmentId = read(first).path("data").path("id").asLong();

        mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "renamed.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", uploadId)
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(attachmentId));

        mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "invalid.png", "image/png", differentPng()))
                        .param("clientUploadId", uploadId)
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversation_attachment WHERE id = ?", Integer.class, attachmentId))
                .isEqualTo(1);
    }

    @Test
    void rejectsInvalidImageAndRemovedMembersCannotUpload() throws Exception {
        Account owner = register("attachment-owner-2", "Attachment Owner 2");
        Account member = register("attachment-member-2", "Attachment Member 2");
        long conversationId = createPrivateConversation(owner, member);

        mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "text.txt", "text/plain", NOT_AN_IMAGE))
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));

        jdbcTemplate.update("""
                UPDATE conversation_member SET status = 'REMOVED', left_at = CURRENT_TIMESTAMP
                WHERE conversation_id = ? AND user_id = ?
                """, conversationId, member.id());
        mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    @Test
    void validatesSupportedImageFormatsAgainstContentNotDeclaredMimeType() throws Exception {
        Account owner = register("format-owner", "Format Owner");
        Account member = register("format-member", "Format Member");
        long conversationId = createPrivateConversation(owner, member);

        uploadWithBytes(conversationId, owner, "photo.jpg", "text/plain", jpegBytes())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.contentType").value("image/jpeg"));
        uploadWithBytes(conversationId, owner, "photo.png", "application/octet-stream", ONE_PIXEL_PNG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.contentType").value("image/png"));
        uploadWithBytes(conversationId, owner, "photo.webp", "image/png", webpBytes())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.contentType").value("image/webp"));
    }

    @Test
    void validatesRequiredUploadPartsUuidAndAuthentication() throws Exception {
        Account owner = register("required-owner", "Required Owner");
        Account member = register("required-member", "Required Member");
        long conversation = createPrivateConversation(owner, member);
        mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversation)
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40000));
        mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversation)
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", "not-a-uuid").header("Authorization", bearer(owner.token())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40000));
        mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversation)
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40100));
    }

    @Test
    void rejectsDamagedOversizedAndOver20MegapixelImages() throws Exception {
        Account owner = register("invalid-format-owner", "Invalid Format Owner");
        Account member = register("invalid-format-member", "Invalid Format Member");
        long conversationId = createPrivateConversation(owner, member);

        uploadWithBytes(conversationId, owner, "damaged.png", "image/png",
                "\u0089PNG\r\n\u001a\nnot-a-real-png".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        uploadWithBytes(conversationId, owner, "too-large.bin", "image/png",
                new byte[10 * 1024 * 1024 + 1])
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        uploadWithBytes(conversationId, owner, "too-many-pixels.png", "image/png", oversizedPngBytes())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        // This has a valid RIFF length, VP8L signature and dimensions but no coded pixels.
        byte[] headerOnlyWebp = Arrays.copyOf(webpBytes(), 26);
        java.nio.ByteBuffer.wrap(headerOnlyWebp).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(4, 18).putInt(16, 5);
        uploadWithBytes(conversationId, owner, "broken.webp", "image/webp", headerOnlyWebp)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        uploadWithBytes(conversationId, owner, "broken.jpg", "image/jpeg", Arrays.copyOf(jpegBytes(), 30))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        uploadWithBytes(conversationId, owner, "fake.png", "image/png", NOT_AN_IMAGE)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversation_attachment WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();
    }

    @Test
    void rejectsExpiredUploadKeyAndScopesIdempotencyToUploaderAndConversation() throws Exception {
        Account owner = register("scope-owner", "Scope Owner");
        Account member = register("scope-member", "Scope Member");
        Account other = register("scope-other", "Scope Other");
        long conversationId = createPrivateConversation(owner, member);
        long otherConversation = createPrivateConversation(owner, other);
        String uuid = UUID.randomUUID().toString();
        for (var target : List.of(new long[]{conversationId, owner.id()},
                new long[]{conversationId, member.id()}, new long[]{otherConversation, owner.id()})) {
            Account uploader = target[1] == owner.id() ? owner : member;
            mockMvc.perform(multipart("/api/conversations/{id}/attachments", target[0])
                            .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                            .param("clientUploadId", uuid).header("Authorization", bearer(uploader.token())))
                    .andExpect(status().isCreated());
        }
        jdbcTemplate.update("UPDATE conversation_attachment SET status = 'EXPIRED' WHERE conversation_id = ? AND uploader_id = ?",
                conversationId, owner.id());
        sqlSessionTemplate.clearCache();
        mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversationId)
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", uuid).header("Authorization", bearer(owner.token())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(40900));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM conversation_attachment WHERE client_upload_id = ?",
                Integer.class, uuid)).isEqualTo(3);
    }

    @Test
    void teamReadUploadAndSendRecheckBothMembershipsForLeftAndRemovedMembers() throws Exception {
        Account owner = register("read-team-owner", "Read Team Owner");
        Account member = register("read-team-member", "Read Team Member");
        TeamChat team = createTeamConversation(owner, member);
        long attachment = uploadPhoto(team.conversationId(), owner, "team.png");
        long pending = uploadPhoto(team.conversationId(), member, "pending.png");
        sendMessage(team.conversationId(), owner, "read-team-image", "", List.of(attachment))
                .andExpect(status().isCreated());
        for (String state : List.of("LEFT", "REMOVED")) {
            for (String table : List.of("team_member", "conversation_member")) {
                jdbcTemplate.update("UPDATE team_member SET status = 'ACTIVE', left_at = NULL WHERE recruitment_id = ? AND user_id = ?",
                        team.recruitmentId(), member.id());
                jdbcTemplate.update("UPDATE conversation_member SET status = 'ACTIVE', left_at = NULL WHERE conversation_id = ? AND user_id = ?",
                        team.conversationId(), member.id());
                String identityColumn = table.equals("team_member") ? "recruitment_id" : "conversation_id";
                long identity = table.equals("team_member") ? team.recruitmentId() : team.conversationId();
                jdbcTemplate.update("UPDATE " + table + " SET status = ?, left_at = CURRENT_TIMESTAMP WHERE "
                        + identityColumn + " = ? AND user_id = ?", state, identity, member.id());
                sqlSessionTemplate.clearCache();
                mockMvc.perform(get("/api/conversation-attachments/{id}/content", attachment)
                                .header("Authorization", bearer(member.token())))
                        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40300));
                uploadWithBytes(team.conversationId(), member, "denied.png", "image/png", ONE_PIXEL_PNG)
                        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40300));
                sendMessage(team.conversationId(), member, "denied", "", List.of(pending))
                        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40300));
            }
        }
    }

    @Test
    void attachedImageCanOnlyBeReadByActiveConversationMembers() throws Exception {
        Account owner = register("attachment-owner-3", "Attachment Owner 3");
        Account member = register("attachment-member-3", "Attachment Member 3");
        Account outsider = register("attachment-outsider-3", "Attachment Outsider 3");
        long conversationId = createPrivateConversation(owner, member);
        long attachmentId = uploadPhoto(conversationId, owner, "pixel.png");

        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40400));

        sendMessage(conversationId, owner, "attachment-message", "", List.of(attachmentId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("IMAGE"));

        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(ONE_PIXEL_PNG));
        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(outsider.token())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        jdbcTemplate.update("""
                UPDATE conversation_member SET status = 'REMOVED', left_at = CURRENT_TIMESTAMP
                WHERE conversation_id = ? AND user_id = ?
                """, conversationId, member.id());
        sqlSessionTemplate.clearCache();
        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    @Test
    void privateBlockPreventsUploadsSendsAndReplaysButPreservesHistory() throws Exception {
        Account owner = register("blocked-owner", "Blocked Owner");
        Account member = register("blocked-member", "Blocked Member");
        long conversationId = createPrivateConversation(owner, member);
        long attachmentId = uploadPhoto(conversationId, owner, "blocked.png");
        long pending = uploadPhoto(conversationId, member, "pending.png");
        sendMessage(conversationId, owner, "blocked-image", "", List.of(attachmentId))
                .andExpect(status().isCreated());

        jdbcTemplate.update("INSERT INTO user_block (blocker_id, blocked_id) VALUES (?, ?)", member.id(), owner.id());
        sqlSessionTemplate.clearCache();
        sendMessage(conversationId, owner, "blocked-image", "", List.of(attachmentId))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
        sendMessage(conversationId, member, "blocked-new", "", List.of(pending))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM conversation_attachment WHERE id = ?",
                String.class, pending)).isEqualTo("UPLOADED");
        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isOk());
        uploadWithBytes(conversationId, member, "blocked.png", "image/png", ONE_PIXEL_PNG)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    @Test
    void preservesImageOrderInSendHistoryIncrementalAndIdempotentRetry() throws Exception {
        Account owner = register("ordered-image-owner", "Ordered Image Owner");
        Account member = register("ordered-image-member", "Ordered Image Member");
        long conversationId = createPrivateConversation(owner, member);
        jdbcTemplate.update("""
                INSERT INTO message (conversation_id, sender_id, client_message_id, content)
                VALUES (?, ?, 'legacy-text', 'historical text')
                """, conversationId, owner.id());
        long legacyId = jdbcTemplate.queryForObject("SELECT id FROM message WHERE conversation_id = ?",
                Long.class, conversationId);
        long firstUploaded = uploadPhoto(conversationId, owner, "second.png");
        long secondUploaded = uploadPhoto(conversationId, owner, "first.png");
        var orderedIds = List.of(secondUploaded, firstUploaded);

        String response = sendMessage(conversationId, owner, "ordered-image-message", " \t", orderedIds)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.content").value("[图片]"))
                .andExpect(jsonPath("$.data.messageType").value("IMAGE"))
                .andExpect(jsonPath("$.data.attachments", hasSize(2)))
                .andExpect(jsonPath("$.data.attachments[0].id").value(secondUploaded))
                .andExpect(jsonPath("$.data.attachments[0].originalName").value("first.png"))
                .andExpect(jsonPath("$.data.attachments[0].contentType").value("image/png"))
                .andExpect(jsonPath("$.data.attachments[0].sizeBytes").value(ONE_PIXEL_PNG.length))
                .andExpect(jsonPath("$.data.attachments[0].width").value(1))
                .andExpect(jsonPath("$.data.attachments[0].height").value(1))
                .andExpect(jsonPath("$.data.attachments[0].contentUrl")
                        .value("/api/conversation-attachments/" + secondUploaded + "/content"))
                .andExpect(jsonPath("$.data.attachments[1].id").value(firstUploaded))
                .andReturn().getResponse().getContentAsString();
        long messageId = read(response).path("data").path("id").asLong();

        sendMessage(conversationId, owner, "ordered-image-message", "", orderedIds)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(messageId))
                .andExpect(jsonPath("$.data.attachments[0].id").value(secondUploaded));
        sendMessage(conversationId, owner, "ordered-image-message", "", List.of(firstUploaded, secondUploaded))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        sendMessage(conversationId, owner, "ordered-image-message", "", List.of(firstUploaded))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        sendMessage(conversationId, owner, "ordered-image-message", "[图片]", orderedIds)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        sendMessage(conversationId, owner, "new-message-key", "", orderedIds)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));

        mockMvc.perform(get("/api/conversations/{id}/messages", conversationId)
                        .param("pageSize", "1")
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].id").value(legacyId))
                .andExpect(jsonPath("$.data.records[0].messageType").value("TEXT"))
                .andExpect(jsonPath("$.data.records[0].attachments", hasSize(0)))
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/conversations/{id}/messages", conversationId)
                        .param("page", "2")
                        .param("pageSize", "1")
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].id").value(messageId))
                .andExpect(jsonPath("$.data.records[0].messageType").value("IMAGE"))
                .andExpect(jsonPath("$.data.records[0].attachments[0].id").value(secondUploaded))
                .andExpect(jsonPath("$.data.records[0].attachments[1].id").value(firstUploaded));
        mockMvc.perform(get("/api/conversations/{id}/messages", conversationId)
                        .param("afterMessageId", String.valueOf(legacyId))
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", hasSize(1)))
                .andExpect(jsonPath("$.data.records[0].id").value(messageId))
                .andExpect(jsonPath("$.data.records[0].attachments[0].id").value(secondUploaded))
                .andExpect(jsonPath("$.data.records[0].attachments[1].id").value(firstUploaded));

        assertThat(jdbcTemplate.queryForList("""
                SELECT attachment_id FROM message_attachment WHERE message_id = ? ORDER BY sort_order
                """, Long.class, messageId)).containsExactlyElementsOf(orderedIds);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM conversation_attachment
                WHERE id IN (?, ?) AND status = 'ATTACHED' AND attached_at IS NOT NULL
                """, Integer.class, firstUploaded, secondUploaded)).isEqualTo(2);
    }

    @Test
    void rejectsMissingForeignAndExpiredAttachmentsWithoutBindingValidOnes() throws Exception {
        Account owner = register("invalid-image-owner", "Invalid Image Owner");
        Account member = register("invalid-image-member", "Invalid Image Member");
        Account other = register("invalid-image-other", "Invalid Image Other");
        long conversationId = createPrivateConversation(owner, member);
        long otherConversationId = createPrivateConversation(owner, other);
        long ready = uploadPhoto(conversationId, owner, "ready.png");
        long foreignUploader = uploadPhoto(conversationId, member, "member.png");
        long foreignConversation = uploadPhoto(otherConversationId, owner, "other.png");
        long expired = uploadPhoto(conversationId, owner, "expired.png");
        jdbcTemplate.update("UPDATE conversation_attachment SET status = 'EXPIRED' WHERE id = ?", expired);
        sqlSessionTemplate.clearCache();

        for (long invalid : List.of(Long.MAX_VALUE, foreignUploader, foreignConversation)) {
            sendMessage(conversationId, owner, "rejected-message", "", List.of(ready, invalid))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40000));
        }
        sendMessage(conversationId, owner, "rejected-message", "", List.of(ready, expired))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM conversation_attachment WHERE id = ?",
                String.class, ready)).isEqualTo("UPLOADED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM message WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM message_attachment WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();
    }

    @Test
    void enforcesAttachmentCountUniqueIdsCombinedSizeAndRequiredTextField() throws Exception {
        Account owner = register("image-limits-owner", "Image Limits Owner");
        Account member = register("image-limits-member", "Image Limits Member");
        long conversationId = createPrivateConversation(owner, member);
        long first = uploadPhoto(conversationId, owner, "first.png");
        long second = uploadPhoto(conversationId, owner, "second.png");
        long third = uploadPhoto(conversationId, owner, "third.png");
        long fourth = uploadPhoto(conversationId, owner, "fourth.png");
        jdbcTemplate.update("UPDATE conversation_attachment SET size_bytes = ? WHERE id IN (?, ?, ?)",
                10 * 1024 * 1024, first, second, third);
        sqlSessionTemplate.clearCache();

        sendMessage(conversationId, owner, "duplicate-ids", "", List.of(first, first))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        sendMessage(conversationId, owner, "too-many-ids", "", List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        sendMessage(conversationId, owner, "too-many-bytes", "", List.of(first, second, third, fourth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        sendMessage(conversationId, owner, "blank-text", " \t", List.of())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        mockMvc.perform(post("/api/conversations/{id}/messages", conversationId)
                        .header("Authorization", bearer(owner.token()))
                        .contentType("application/json")
                        .content("""
                                {"clientMessageId":"missing-text","attachmentIds":[%d]}
                                """.formatted(first)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
        sendMessage(conversationId, owner, "exact-size-limit", "", List.of(first, second, third))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.attachments", hasSize(3)));
    }

    @Test
    void teamUploadRequiresBothActiveConversationAndTeamMembership() throws Exception {
        Account owner = register("attachment-team-owner", "Attachment Team Owner");
        Account member = register("attachment-team-member", "Attachment Team Member");
        TeamChat team = createTeamConversation(owner, member);

        jdbcTemplate.update("""
                UPDATE team_member SET status = 'REMOVED', left_at = CURRENT_TIMESTAMP
                WHERE recruitment_id = ? AND user_id = ?
                """, team.recruitmentId(), member.id());

        mockMvc.perform(multipart("/api/conversations/{id}/attachments", team.conversationId())
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    @Test
    void sendsMixedTeamMessageAndRechecksMembershipBeforeNewSendsAndRetries() throws Exception {
        Account owner = register("team-mixed-owner", "Team Mixed Owner");
        Account member = register("team-mixed-member", "Team Mixed Member");
        TeamChat team = createTeamConversation(owner, member);
        long conversationId = team.conversationId();
        String textResponse = sendMessage(conversationId, owner, "team-text", "team started", List.of())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("TEXT"))
                .andExpect(jsonPath("$.data.attachments", hasSize(0)))
                .andReturn().getResponse().getContentAsString();
        long textId = read(textResponse).path("data").path("id").asLong();
        long attachmentId = uploadPhoto(conversationId, member, "team.png");
        long unsentId = uploadPhoto(conversationId, member, "unsent.png");
        String caption = "  team design preview  ";

        String response = sendMessage(conversationId, member, "team-mixed", caption, List.of(attachmentId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("MIXED"))
                .andExpect(jsonPath("$.data.content").value(caption))
                .andExpect(jsonPath("$.data.attachments[0].id").value(attachmentId))
                .andReturn().getResponse().getContentAsString();
        long messageId = read(response).path("data").path("id").asLong();
        sendMessage(conversationId, member, "team-mixed", caption, List.of(attachmentId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(messageId));
        mockMvc.perform(get("/api/conversations/{id}/messages", conversationId)
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", hasSize(2)))
                .andExpect(jsonPath("$.data.records[1].id").value(messageId))
                .andExpect(jsonPath("$.data.records[1].attachments[0].id").value(attachmentId));
        mockMvc.perform(get("/api/conversations/{id}/messages", conversationId)
                        .param("afterMessageId", String.valueOf(textId))
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", hasSize(1)))
                .andExpect(jsonPath("$.data.records[0].messageType").value("MIXED"))
                .andExpect(jsonPath("$.data.records[0].attachments[0].id").value(attachmentId));

        for (String memberStatus : List.of("LEFT", "REMOVED")) {
            jdbcTemplate.update("""
                    UPDATE team_member SET status = ?, left_at = CURRENT_TIMESTAMP
                    WHERE recruitment_id = ? AND user_id = ?
                    """, memberStatus, team.recruitmentId(), member.id());
            sqlSessionTemplate.clearCache();
            sendMessage(conversationId, member, "team-mixed", caption, List.of(attachmentId))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40300));
            sendMessage(conversationId, member, "team-new", "", List.of(unsentId))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40300));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM conversation_attachment WHERE id = ?",
                String.class, unsentId)).isEqualTo("UPLOADED");
    }

    @Test
    void privateMixedRetryCountsOnceAndReadPositionCannotMoveBackwards() throws Exception {
        Account owner = register("mixed-sender", "Sender");
        Account member = register("mixed-reader", "Reader");
        long id = createPrivateConversation(owner, member);
        String text = mockMvc.perform(post("/api/conversations/{id}/messages", id)
                        .header("Authorization", bearer(owner.token()))
                        .contentType("application/json")
                        .content("{\"clientMessageId\":\"legacy-client\",\"content\":\"hello\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("TEXT"))
                .andExpect(jsonPath("$.data.attachments", hasSize(0)))
                .andReturn().getResponse().getContentAsString();
        long textId = read(text).path("data").path("id").asLong();
        var ids = List.of(uploadPhoto(id, owner, "caption.png"));
        String mixed = sendMessage(id, owner, "caption", "preview", ids)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("MIXED"))
                .andReturn().getResponse().getContentAsString();
        long mixedId = read(mixed).path("data").path("id").asLong();
        sendMessage(id, owner, "caption", "preview", ids)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(mixedId));
        sendMessage(id, owner, "caption", "edited", ids)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        mockMvc.perform(get("/api/conversations/{id}/messages", id)
                        .header("Authorization", bearer(member.token()))
                        .param("afterMessageId", Long.toString(textId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", hasSize(1)))
                .andExpect(jsonPath("$.data.records[0].id").value(mixedId))
                .andExpect(jsonPath("$.data.unreadCount").value(2));
        for (long cursor : List.of(mixedId, textId)) {
            mockMvc.perform(patch("/api/conversations/{id}/read", id)
                            .header("Authorization", bearer(member.token()))
                            .contentType("application/json")
                            .content("{\"lastReadMessageId\":" + cursor + "}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.lastReadMessageId").value(mixedId))
                    .andExpect(jsonPath("$.data.unreadCount").value(0));
        }
    }

    @Test
    void teamImagesKeepRequestOrderAndRejectSourceChangesOnRetry() throws Exception {
        Account owner = register("image-leader", "Leader");
        Account member = register("image-member", "Member");
        TeamChat team = createTeamConversation(owner, member);
        long id = team.conversationId();
        String text = sendMessage(id, owner, "before-photos", "hello", List.of())
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String cursor = read(text).path("data").path("id").asText();
        long first = uploadPhoto(id, member, "first.png");
        long second = uploadPhoto(id, member, "second.png");
        var ids = List.of(second, first);
        String sent = sendMessage(id, member, "photos", "", ids, team.recruitmentId())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.messageType").value("IMAGE"))
                .andExpect(jsonPath("$.data.sourceRecruitmentId").value(team.recruitmentId()))
                .andExpect(jsonPath("$.data.attachments[0].id").value(second))
                .andExpect(jsonPath("$.data.attachments[1].id").value(first))
                .andReturn().getResponse().getContentAsString();
        long messageId = read(sent).path("data").path("id").asLong();
        for (var query : List.of(get("/api/conversations/{id}/messages", id).param("page", "2").param("pageSize", "1"),
                get("/api/conversations/{id}/messages", id).param("afterMessageId", cursor))) {
            mockMvc.perform(query.header("Authorization", bearer(owner.token())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.records", hasSize(1)))
                    .andExpect(jsonPath("$.data.records[0].id").value(messageId))
                    .andExpect(jsonPath("$.data.records[0].attachments[0].id").value(second))
                    .andExpect(jsonPath("$.data.records[0].attachments[1].id").value(first));
        }
        sendMessage(id, member, "photos", "", ids, team.recruitmentId())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(messageId));
        sendMessage(id, member, "photos", "", ids)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        sendMessage(id, member, "photos", "", ids, Long.MAX_VALUE)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40900));
        sendMessage(id, member, "new-key", "", ids, Long.MAX_VALUE)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40400));
    }

    private TeamChat createTeamConversation(Account owner, Account member) throws Exception {
        String recruitmentResponse = mockMvc.perform(post("/api/recruitments")
                        .header("Authorization", bearer(owner.token()))
                        .contentType("application/json")
                        .content("{\"categoryId\":1,\"title\":\"Attachment team\","
                                + "\"purpose\":\"image upload\",\"maxMembers\":3,\"publish\":true}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long recruitmentId = read(recruitmentResponse).path("data").path("id").asLong();
        jdbcTemplate.update("""
                INSERT INTO team_member (recruitment_id, user_id, role, status)
                VALUES (?, ?, 'MEMBER', 'ACTIVE')
                """, recruitmentId, member.id());
        jdbcTemplate.update("""
                INSERT INTO conversation (type, recruitment_id, status)
                VALUES ('TEAM', ?, 'ACTIVE')
                """, recruitmentId);
        long conversationId = jdbcTemplate.queryForObject("SELECT id FROM conversation WHERE recruitment_id = ?",
                Long.class, recruitmentId);
        jdbcTemplate.update("INSERT INTO conversation_member (conversation_id, user_id, status) VALUES (?, ?, 'ACTIVE')",
                conversationId, owner.id());
        jdbcTemplate.update("INSERT INTO conversation_member (conversation_id, user_id, status) VALUES (?, ?, 'ACTIVE')",
                conversationId, member.id());

        return new TeamChat(conversationId, recruitmentId);
    }

    private long uploadPhoto(long conversationId, Account uploader, String filename) throws Exception {
        String response = mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversationId)
                        .file(new MockMultipartFile("file", filename, "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(uploader.token())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return read(response).path("data").path("id").asLong();
    }

    private ResultActions uploadWithBytes(long conversationId, Account uploader, String filename,
                                          String contentType, byte[] bytes) throws Exception {
        return mockMvc.perform(multipart("/api/conversations/{id}/attachments", conversationId)
                .file(new MockMultipartFile("file", filename, contentType, bytes))
                .param("clientUploadId", UUID.randomUUID().toString())
                .header("Authorization", bearer(uploader.token())));
    }

    private ResultActions sendMessage(long conversationId, Account sender, String clientMessageId,
                                      String message, List<Long> attachmentIds) throws Exception {
        return sendMessage(conversationId, sender, clientMessageId, message, attachmentIds, null);
    }

    private ResultActions sendMessage(long conversationId, Account sender, String clientMessageId,
                                      String message, List<Long> attachmentIds, Long sourceId) throws Exception {
        var request = objectMapper.createObjectNode().put("clientMessageId", clientMessageId).put("content", message);
        if (sourceId != null) {
            request.put("sourceRecruitmentId", sourceId);
        }
        request.set("attachmentIds", objectMapper.valueToTree(attachmentIds));
        return mockMvc.perform(post("/api/conversations/{id}/messages", conversationId)
                .header("Authorization", bearer(sender.token()))
                .contentType("application/json")
                .content(objectMapper.writeValueAsBytes(request)));
    }

    private long createPrivateConversation(Account owner, Account member) throws Exception {
        String response = mockMvc.perform(post("/api/conversations/private")
                        .header("Authorization", bearer(owner.token()))
                        .contentType("application/json")
                        .content("{\"targetUserId\":" + member.id() + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return read(response).path("data").path("id").asLong();
    }

    private Account register(String username, String displayName) throws Exception {
        String response = mockMvc.perform(post("/api/auth/register")
                        .contentType("application/json")
                        .content("{\"username\":\"" + username
                                + "\",\"password\":\"password123\",\"displayName\":\""
                                + displayName + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.token", notNullValue()))
                .andReturn().getResponse().getContentAsString();
        JsonNode data = read(response).path("data");
        return new Account(data.path("user").path("id").asLong(), data.path("token").asText());
    }

    private JsonNode read(String response) throws Exception {
        return objectMapper.readTree(response);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    @AfterAll
    static void removeTestStorage() throws Exception {
        try (var paths = Files.walk(STORAGE_ROOT)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception exception) {
                    throw new IllegalStateException("test attachment storage could not be removed", exception);
                }
            });
        }
    }

    private static Path createStorageRoot() {
        try {
            return Files.createTempDirectory("teamflow-attachment-test-");
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private byte[] differentPng() throws Exception {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xff0000);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private byte[] jpegBytes() throws Exception {
        BufferedImage image = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xff00ff);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "jpeg", output);
            return output.toByteArray();
        }
    }

    private byte[] oversizedPngBytes() throws Exception {
        BufferedImage image = new BufferedImage(4473, 4473, BufferedImage.TYPE_BYTE_GRAY);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private byte[] webpBytes() {
        return Base64.getDecoder().decode(
                "UklGRj4AAABXRUJQVlA4TDIAAAAvD8ADEAoFbRs5YJ/k87vxE0DUnqLkpuv9nwC2jsvM5URySxFwzycsyb30B/TYAhVbAQ==");
    }

    private record Account(Long id, String token) {
    }

    private record TeamChat(long conversationId, long recruitmentId) {
    }
}

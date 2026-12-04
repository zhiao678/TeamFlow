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
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.UUID;

import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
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
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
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
    void attachedImageCanOnlyBeReadByActiveConversationMembers() throws Exception {
        Account owner = register("attachment-owner-3", "Attachment Owner 3");
        Account member = register("attachment-member-3", "Attachment Member 3");
        Account outsider = register("attachment-outsider-3", "Attachment Outsider 3");
        long conversationId = createPrivateConversation(owner, member);
        String uploadId = UUID.randomUUID().toString();
        String response = mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", uploadId)
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long attachmentId = read(response).path("data").path("id").asLong();

        mockMvc.perform(get("/api/conversation-attachments/" + attachmentId + "/content")
                        .header("Authorization", bearer(owner.token())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40400));

        jdbcTemplate.update("""
                INSERT INTO message (conversation_id, sender_id, client_message_id, content)
                VALUES (?, ?, 'attachment-message', '[图片]')
                """, conversationId, owner.id());
        Long messageId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM message", Long.class);
        jdbcTemplate.update("""
                UPDATE conversation_attachment SET status = 'ATTACHED', attached_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, attachmentId);
        jdbcTemplate.update("""
                INSERT INTO message_attachment (conversation_id, message_id, attachment_id, sort_order)
                VALUES (?, ?, ?, 0)
                """, conversationId, messageId, attachmentId);
        sqlSessionTemplate.clearCache();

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
    void teamUploadRequiresBothActiveConversationAndTeamMembership() throws Exception {
        Account owner = register("attachment-team-owner", "Attachment Team Owner");
        Account member = register("attachment-team-member", "Attachment Team Member");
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
        long conversationId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM conversation", Long.class);
        jdbcTemplate.update("INSERT INTO conversation_member (conversation_id, user_id, status) VALUES (?, ?, 'ACTIVE')",
                conversationId, owner.id());
        jdbcTemplate.update("INSERT INTO conversation_member (conversation_id, user_id, status) VALUES (?, ?, 'ACTIVE')",
                conversationId, member.id());

        jdbcTemplate.update("""
                UPDATE team_member SET status = 'REMOVED', left_at = CURRENT_TIMESTAMP
                WHERE recruitment_id = ? AND user_id = ?
                """, recruitmentId, member.id());

        mockMvc.perform(multipart("/api/conversations/" + conversationId + "/attachments")
                        .file(new MockMultipartFile("file", "pixel.png", "image/png", ONE_PIXEL_PNG))
                        .param("clientUploadId", UUID.randomUUID().toString())
                        .header("Authorization", bearer(member.token())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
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

    private record Account(Long id, String token) {
    }
}

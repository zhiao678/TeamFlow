package com.teamflow.backend.service.impl;

import com.teamflow.backend.common.auth.CurrentUserContext;
import com.teamflow.backend.common.exception.BusinessException;
import com.teamflow.backend.common.exception.ErrorCode;
import com.teamflow.backend.dto.SendMessageRequest;
import com.teamflow.backend.entity.ConversationAttachment;
import com.teamflow.backend.mapper.ConversationAttachmentMapper;
import com.teamflow.backend.service.AttachmentStorage;
import com.teamflow.backend.service.ConversationService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("recruitment-test")
class ConversationAttachmentLifecycleTests {
    private static final Path ROOT = createRoot();
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    @Autowired private ConversationAttachmentService uploads;
    @Autowired private ConversationAttachmentCleanup cleanup;
    @Autowired private ConversationService conversations;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @SpyBean private ConversationAttachmentMapper mapper;
    @SpyBean private AttachmentStorage storage;
    private TransactionTemplate transactions;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:attachment_lifecycle;MODE=MySQL;"
                + "DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        registry.add("teamflow.attachments.local-root", ROOT::toString);
    }

    @BeforeEach
    void prepare() {
        transactions = new TransactionTemplate(transactionManager);
        jdbc.update("DELETE FROM message_attachment");
        jdbc.update("DELETE FROM message");
        jdbc.update("DELETE FROM conversation_attachment");
        jdbc.update("DELETE FROM conversation_member");
        jdbc.update("DELETE FROM conversation");
        jdbc.update("MERGE INTO `user` (id, username, password_hash, display_name) KEY(id) VALUES (71, 'lifecycle-a', 'unused', 'A')");
        jdbc.update("MERGE INTO `user` (id, username, password_hash, display_name) KEY(id) VALUES (72, 'lifecycle-b', 'unused', 'B')");
        jdbc.update("INSERT INTO conversation (id, type, direct_user_low_id, direct_user_high_id) VALUES (71, 'DIRECT', 71, 72)");
        jdbc.update("INSERT INTO conversation_member (conversation_id, user_id) VALUES (71, 71), (71, 72)");
        CurrentUserContext.set(71L);
    }

    @AfterEach
    void clearIdentity() {
        CurrentUserContext.clear();
    }

    @Test
    void expirationIsCommittedBeforeObjectDeletionAndFailedDeletionRetries() throws Exception {
        long old = upload();
        String key = key(old);
        jdbc.update("UPDATE conversation_attachment SET created_at = ? WHERE id = ?", LocalDateTime.now().minusHours(25), old);
        doAnswer(invocation -> {
            assertThat(status(old)).isEqualTo("EXPIRED");
            // A separate connection can see the state: object deletion follows the DB commit.
            try (var connection = jdbc.getDataSource().getConnection();
                 var query = connection.prepareStatement("SELECT status FROM conversation_attachment WHERE id = ?")) {
                query.setLong(1, old);
                try (var result = query.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString(1)).isEqualTo("EXPIRED");
                }
            }
            throw new IOException("simulated deletion outage");
        }).when(storage).delete(key);

        cleanup.expireAbandonedUploads();
        assertThat(status(old)).isEqualTo("EXPIRED");
        assertThat(Files.exists(ROOT.resolve(key))).isTrue();
        assertThat(jdbc.queryForObject("SELECT object_deleted_at FROM conversation_attachment WHERE id = ?", LocalDateTime.class, old)).isNull();

        doCallRealMethod().when(storage).delete(key);
        cleanup.expireAbandonedUploads();
        assertThat(Files.exists(ROOT.resolve(key))).isFalse();
        assertThat(jdbc.queryForObject("SELECT object_deleted_at FROM conversation_attachment WHERE id = ?", LocalDateTime.class, old)).isNotNull();
        assertThat(mapper.selectExpiredUploads(LocalDateTime.now(), 100)).isEmpty();
    }

    @Test
    void cleanupRollbackKeepsUploadedStateAndObject() throws Exception {
        long old = upload();
        String key = key(old);
        jdbc.update("UPDATE conversation_attachment SET created_at = ? WHERE id = ?", LocalDateTime.now().minusHours(25), old);
        transactions.executeWithoutResult(tx -> {
            cleanup.expireAbandonedUploads();
            assertThat(status(old)).isEqualTo("EXPIRED");
            assertThat(Files.exists(ROOT.resolve(key))).isTrue();
            tx.setRollbackOnly();
        });
        assertThat(status(old)).isEqualTo("UPLOADED");
        assertThat(Files.exists(ROOT.resolve(key))).isTrue();
    }

    @Test
    void cleanupLeavesRecentAndAttachedImagesAloneAndCanProcessMoreThanOneBatch() throws Exception {
        long recent = upload();
        jdbc.update("UPDATE conversation_attachment SET created_at = ? WHERE id = ?", LocalDateTime.now().minusHours(23), recent);
        long attached = upload();
        jdbc.update("UPDATE conversation_attachment SET status = 'ATTACHED', attached_at = CURRENT_TIMESTAMP, created_at = ? WHERE id = ?",
                LocalDateTime.now().minusDays(2), attached);
        for (int index = 0; index < 101; index++) {
            long old = upload();
            jdbc.update("UPDATE conversation_attachment SET created_at = ? WHERE id = ?", LocalDateTime.now().minusDays(2), old);
        }
        cleanup.expireAbandonedUploads();
        cleanup.expireAbandonedUploads();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_attachment WHERE status = 'EXPIRED' AND object_deleted_at IS NOT NULL", Integer.class)).isEqualTo(101);
        assertThat(status(recent)).isEqualTo("UPLOADED");
        assertThat(status(attached)).isEqualTo("ATTACHED");
        assertThat(Files.exists(ROOT.resolve(key(recent)))).isTrue();
        assertThat(Files.exists(ROOT.resolve(key(attached)))).isTrue();
    }

    @Test
    void metadataInsertFailureRemovesTheNewObject() throws Exception {
        long before = objectCount();
        doThrow(new DataIntegrityViolationException("injected metadata failure")).when(mapper).insert(any(ConversationAttachment.class));
        assertThatThrownBy(this::upload).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_attachment", Integer.class)).isZero();
        assertThat(objectCount()).isEqualTo(before);
    }

    @Test
    void enclosingTransactionRollbackRemovesInsertedMetadataAndObject() throws Exception {
        long before = objectCount();
        transactions.executeWithoutResult(tx -> {
            long id = upload();
            assertThat(status(id)).isEqualTo("UPLOADED");
            assertThat(Files.exists(ROOT.resolve(key(id)))).isTrue();
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_attachment", Integer.class)).isZero();
        assertThat(objectCount()).isEqualTo(before);
    }

    @Test
    void concurrentUploadRetriesCreateOneMetadataRowAndOneObject() throws Exception {
        long before = objectCount();
        String uuid = UUID.randomUUID().toString();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<com.teamflow.backend.vo.AttachmentUploadResult> request = () -> {
            CurrentUserContext.set(71L);
            try {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
                return uploads.upload(71L, uuid, new MockMultipartFile("file", "pixel.png", "image/png", PNG));
            } finally {
                CurrentUserContext.clear();
            }
        };
        try {
            var first = executor.submit(request);
            var second = executor.submit(request);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var a = first.get(20, TimeUnit.SECONDS);
            var b = second.get(20, TimeUnit.SECONDS);
            assertThat(a.attachment().id()).isEqualTo(b.attachment().id());
            assertThat(a.created()).isNotEqualTo(b.created());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_attachment", Integer.class)).isEqualTo(1);
            assertThat(objectCount()).isEqualTo(before + 1);
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void schemaEnforcesAttachmentLimitsWithoutIntegerOverflow() {
        long id = upload();
        for (String assignment : java.util.List.of("size_bytes = 10485761", "width = 2147483647, height = 2147483647",
                "status = 'INVALID'", "content_type = 'image/svg+xml'")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE conversation_attachment SET " + assignment + " WHERE id = ?", id))
                    .isInstanceOf(DataAccessException.class);
        }
    }

    @Test
    void schemaPreservesLegacyMessageDefaultsAndEnforcesLinkConstraints() {
        long id = upload();
        jdbc.update("INSERT INTO message (id, conversation_id, sender_id, client_message_id, content) VALUES (71, 71, 71, 'schema', '历史消息')");
        assertThat(jdbc.queryForObject("SELECT message_type FROM message WHERE id = 71", String.class)).isEqualTo("TEXT");
        for (String assignment : List.of("message_type = 'image'", "message_type = 'INVALID'", "content = ' '",
                "created_at = NULL")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE message SET " + assignment + " WHERE id = 71"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        String link = "INSERT INTO message_attachment (conversation_id, message_id, attachment_id, sort_order) VALUES (71, 71, ?, ?)";
        for (int order : List.of(-1, 9)) {
            assertThatThrownBy(() -> jdbc.update(link, id, order)).isInstanceOf(DataIntegrityViolationException.class);
        }
        jdbc.update(link, id, 8);
        assertThatThrownBy(() -> jdbc.update(link, id, 0)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void cleanupWinsAfterSendValidationAndRollsBackTheMessage() throws Exception {
        long old = oldUpload();
        long recent = upload();
        var request = new SendMessageRequest("race", "", null, List.of(recent, old));
        contend(cleanup::expireAbandonedUploads, () ->
                assertThatThrownBy(() -> conversations.sendMessage(71L, request))
                        .isInstanceOfSatisfying(BusinessException.class,
                                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONFLICT)));

        assertNoMessage();
        assertThat(status(old)).isEqualTo("EXPIRED");
        assertThat(ROOT.resolve(key(old))).doesNotExist();
        assertThat(status(recent)).isEqualTo("UPLOADED");
        assertThat(ROOT.resolve(key(recent))).exists();
    }

    @Test
    void sendWinsAndWaitingCleanupPreservesTheLinkedObject() throws Exception {
        long old = oldUpload();
        var request = new SendMessageRequest("race", "", null, List.of(old));
        contend(() -> conversations.sendMessage(71L, request), cleanup::expireAbandonedUploads);

        assertThat(status(old)).isEqualTo("ATTACHED");
        assertThat(ROOT.resolve(key(old))).exists();
        assertThat(jdbc.queryForObject("SELECT attachment_id FROM message_attachment", Long.class)).isEqualTo(old);
        assertThat(jdbc.queryForObject("SELECT object_deleted_at FROM conversation_attachment", LocalDateTime.class))
                .isNull();
    }

    @Test
    void concurrentMessageRetryReturnsTheCommittedIdAndLinksOnce() throws Exception {
        var request = new SendMessageRequest("retry", "caption", null, List.of(upload(), upload()));
        var id = new AtomicLong();
        contend(() -> id.set(conversations.sendMessage(71L, request).id()),
                () -> assertThat(conversations.sendMessage(71L, request).id()).isEqualTo(id.get()));
        assertThat(jdbc.queryForObject("SELECT id FROM message", Long.class)).isEqualTo(id.get());
        assertThat(jdbc.queryForList("SELECT attachment_id FROM message_attachment ORDER BY sort_order", Long.class))
                .containsExactlyElementsOf(request.attachmentIds());
    }

    // Hold the first transaction open until the second connection actually waits on its lock.
    private void contend(Runnable first, Runnable second) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var waiting = transactions.execute(tx -> {
                first.run();
                var future = executor.submit(() -> {
                    CurrentUserContext.set(71L);
                    try {
                        second.run();
                    } finally {
                        CurrentUserContext.clear();
                    }
                });
                await().pollInSameThread().atMost(5, TimeUnit.SECONDS).until(() ->
                        jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.sessions WHERE blocker_id = SESSION_ID()",
                                Integer.class) == 1);
                return future;
            });
            waiting.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failedMessageInsertOrSecondLinkLeavesBothUploadsReusable() {
        var request = new SendMessageRequest("rollback", "", null, List.of(upload(), upload()));
        for (String table : List.of("message", "message_attachment")) {
            String check = table.equals("message") ? "client_message_id <> 'rollback'" : "sort_order <> 1";
            jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT fail_send CHECK (" + check + ")");
            try {
                assertThatThrownBy(() -> conversations.sendMessage(71L, request))
                        .isInstanceOf(DataIntegrityViolationException.class)
                        .hasMessageContaining("fail_send");
            } finally {
                jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT fail_send");
            }
            assertNoMessage();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM conversation_attachment
                    WHERE status = 'UPLOADED' AND attached_at IS NULL
                    """, Integer.class)).isEqualTo(2);
        }
        assertThat(conversations.sendMessage(71L, request).attachments()).hasSize(2);
    }

    private void assertNoMessage() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM message", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM message_attachment", Integer.class)).isZero();
    }

    private long oldUpload() {
        long id = upload();
        jdbc.update("UPDATE conversation_attachment SET created_at = ? WHERE id = ?", LocalDateTime.now().minusDays(2), id);
        return id;
    }

    private long upload() {
        return uploads.upload(71L, UUID.randomUUID().toString(), new MockMultipartFile("file", "pixel.png", "image/png", PNG)).attachment().id();
    }

    private String key(long id) {
        return jdbc.queryForObject("SELECT storage_key FROM conversation_attachment WHERE id = ?", String.class, id);
    }

    private String status(long id) {
        return jdbc.queryForObject("SELECT status FROM conversation_attachment WHERE id = ?", String.class, id);
    }

    private long objectCount() throws IOException {
        try (var paths = Files.list(ROOT)) {
            return paths.count();
        }
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("teamflow-lifecycle-");
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @AfterAll
    static void removeRoot() throws IOException {
        try (var paths = Files.walk(ROOT)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}

package com.teamflow.backend.service.impl;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationAttachmentStorageTests {

    @Test
    void storesObjectsUnderPrivateRootAndRejectsPathTraversalKeys() throws Exception {
        var root = Files.createTempDirectory("teamflow-storage-test-");
        try {
            LocalAttachmentStorage storage = new LocalAttachmentStorage(root.toString());
            String key = storage.store(new byte[]{1, 2, 3});
            assertThat(key).matches("[0-9a-f-]{36}\\.bin");
            assertThat(storage.read(key)).containsExactly(1, 2, 3);
            assertThatThrownBy(() -> storage.read("../outside.bin"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.delete("nested/evil.bin"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.read("------------------------------------.bin"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.read(null)).isInstanceOf(IllegalArgumentException.class);
            storage.delete(key);
            storage.delete(key);
            assertThat(Files.exists(root.resolve(key))).isFalse();
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception exception) {
                        throw new IllegalStateException(exception);
                    }
                });
            }
        }
    }
}

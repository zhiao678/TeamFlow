package com.teamflow.backend.service.impl;

import com.teamflow.backend.service.AttachmentStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

@Component
public class LocalAttachmentStorage implements AttachmentStorage {
    private final Path root;

    public LocalAttachmentStorage(
            @Value("${teamflow.attachments.local-root:${java.io.tmpdir}/teamflow-private-attachments}") String root
    ) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public String store(byte[] content) throws IOException {
        Files.createDirectories(root);
        String key = UUID.randomUUID() + ".bin";
        Path destination = resolve(key);
        Path temporary = resolve(UUID.randomUUID() + ".tmp");
        try {
            Files.write(temporary, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveUnsupported) {
                Files.move(temporary, destination);
            }
            return key;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public byte[] read(String storageKey) throws IOException {
        return Files.readAllBytes(resolve(storageKey));
    }

    @Override
    public void delete(String storageKey) throws IOException {
        Files.deleteIfExists(resolve(storageKey));
    }

    private Path resolve(String storageKey) {
        if (storageKey == null || !storageKey.matches("[0-9a-fA-F-]{36}\\.(bin|tmp)")) {
            throw new IllegalArgumentException("invalid storage key");
        }
        Path path = root.resolve(storageKey).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("invalid storage key");
        }
        return path;
    }
}

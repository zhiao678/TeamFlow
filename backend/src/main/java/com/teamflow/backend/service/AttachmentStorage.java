package com.teamflow.backend.service;

import java.io.IOException;

public interface AttachmentStorage {
    String store(byte[] content) throws IOException;

    byte[] read(String storageKey) throws IOException;

    void delete(String storageKey) throws IOException;
}

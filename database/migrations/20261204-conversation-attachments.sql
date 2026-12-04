-- Apply to the selected recruitment database after the existing recruitment migrations.
-- Adds private conversation image attachment metadata without rewriting messages.
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `conversation_attachment` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `conversation_id` BIGINT UNSIGNED NOT NULL,
    `uploader_id` BIGINT UNSIGNED NOT NULL,
    `client_upload_id` VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    `original_name` VARCHAR(255) NOT NULL,
    `storage_key` VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    `content_type` VARCHAR(100) NOT NULL,
    `sha256` CHAR(64) COLLATE ascii_bin NOT NULL,
    `size_bytes` BIGINT UNSIGNED NOT NULL,
    `width` INT UNSIGNED NOT NULL,
    `height` INT UNSIGNED NOT NULL,
    `status` VARCHAR(20) NOT NULL DEFAULT 'UPLOADED',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `attached_at` DATETIME NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_conversation_attachment_upload` (`conversation_id`, `uploader_id`, `client_upload_id`),
    UNIQUE KEY `uk_conversation_attachment_storage_key` (`storage_key`),
    UNIQUE KEY `uk_conversation_attachment_conversation_id` (`conversation_id`, `id`),
    KEY `idx_conversation_attachment_cleanup` (`status`, `created_at`, `id`),
    CONSTRAINT `chk_conversation_attachment_status`
        CHECK (`status` IN ('UPLOADED', 'ATTACHED', 'EXPIRED')),
    CONSTRAINT `chk_conversation_attachment_size`
        CHECK (`size_bytes` BETWEEN 1 AND 10485760),
    CONSTRAINT `chk_conversation_attachment_dimensions`
        CHECK (`width` > 0 AND `height` > 0 AND `width` * `height` <= 20000000),
    CONSTRAINT `chk_conversation_attachment_type`
        CHECK (`content_type` IN ('image/jpeg', 'image/png', 'image/webp')),
    CONSTRAINT `fk_conversation_attachment_conversation`
        FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT `fk_conversation_attachment_uploader`
        FOREIGN KEY (`uploader_id`) REFERENCES `user` (`id`)
        ON UPDATE RESTRICT ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `message_attachment` (
    `conversation_id` BIGINT UNSIGNED NOT NULL,
    `message_id` BIGINT UNSIGNED NOT NULL,
    `attachment_id` BIGINT UNSIGNED NOT NULL,
    `sort_order` SMALLINT UNSIGNED NOT NULL,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`conversation_id`, `message_id`, `sort_order`),
    UNIQUE KEY `uk_message_attachment_attachment` (`attachment_id`),
    CONSTRAINT `chk_message_attachment_order` CHECK (`sort_order` < 9),
    CONSTRAINT `fk_message_attachment_message`
        FOREIGN KEY (`conversation_id`, `message_id`) REFERENCES `message` (`conversation_id`, `id`)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT `fk_message_attachment_attachment`
        FOREIGN KEY (`conversation_id`, `attachment_id`)
        REFERENCES `conversation_attachment` (`conversation_id`, `id`)
        ON UPDATE RESTRICT ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

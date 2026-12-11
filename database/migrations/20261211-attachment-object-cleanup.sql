-- Run on the selected database after 20261204-conversation-attachments.sql.
-- Keep EXPIRED metadata for upload idempotency, and stop selecting deleted objects.
SET @upgrade_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
        AND table_name = 'conversation_attachment' AND column_name = 'object_deleted_at'),
    'SELECT 1',
    'ALTER TABLE `conversation_attachment` ADD COLUMN `object_deleted_at` DATETIME NULL AFTER `attached_at`');
PREPARE upgrade_statement FROM @upgrade_sql;
EXECUTE upgrade_statement;
DEALLOCATE PREPARE upgrade_statement;

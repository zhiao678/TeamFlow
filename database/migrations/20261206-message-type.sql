-- Apply to the selected recruitment database after 20261204-conversation-attachments.sql.
-- MySQL 8.0.16+ is required for enforced CHECK constraints.
-- Existing messages inherit TEXT, and the column and its constraint are added together.
SET NAMES utf8mb4;

SET @upgrade_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
        AND table_name = 'message' AND column_name = 'message_type'),
    'SELECT 1',
    'ALTER TABLE `message`
        ADD COLUMN `message_type` VARCHAR(20) NOT NULL DEFAULT ''TEXT'' AFTER `content`,
        ADD CONSTRAINT `chk_message_type` CHECK (CAST(`message_type` AS BINARY) IN (''TEXT'', ''IMAGE'', ''MIXED''))');
PREPARE upgrade_statement FROM @upgrade_sql;
EXECUTE upgrade_statement;
DEALLOCATE PREPARE upgrade_statement;

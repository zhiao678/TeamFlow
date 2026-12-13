param(
    [string]$MySqlBase = 'C:\Program Files\MySQL\MySQL Server 8.0'
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('teamflow-migration-' + [guid]::NewGuid())
$dataRoot = Join-Path $testRoot 'data'
$server = Join-Path $MySqlBase 'bin/mysqld.exe'
$client = Join-Path $MySqlBase 'bin/mysql.exe'
$memoryName = 'TeamFlowMigration' + [guid]::NewGuid().ToString('N')
$serverProcess = $null
New-Item -ItemType Directory -Path $testRoot | Out-Null

# Shared memory with a unique name: never connect to the user's TCP MySQL service.
$clientArgs = @('--no-defaults', '--protocol=MEMORY', "--shared-memory-base-name=$memoryName",
    '--user=root', '--default-character-set=utf8mb4', '--batch', '--skip-column-names')

function Invoke-TestSql([string]$Sql) {
    $result = $Sql | & $client @clientArgs 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Isolated MySQL failed: $result" }
    return ($result -join "`n")
}

function Assert-RejectedSql([string]$Sql, [int]$ExpectedError = 3819) {
    $Sql = "USE chat_upgrade; $Sql"
    $result = $Sql | & $client @clientArgs 2>&1
    if ($LASTEXITCODE -eq 0 -or ($result -join ' ') -notmatch "ERROR $ExpectedError ") {
        throw "Expected MySQL error $ExpectedError for $Sql, got $result"
    }
}

function Get-ChatSchema {
    $ddl = Invoke-TestSql 'USE chat_upgrade; SHOW CREATE TABLE message; SHOW CREATE TABLE conversation_attachment; SHOW CREATE TABLE message_attachment;'
    return $ddl -replace 'AUTO_INCREMENT=\d+ ', ''
}

try {
    & $server '--no-defaults' '--initialize-insecure' "--basedir=$MySqlBase" "--datadir=$dataRoot" "--log-error=$testRoot/initialize.log"
    if ($LASTEXITCODE -ne 0) { throw "Initialization failed; see $testRoot" }
    $serverArgs = @('--no-defaults', "--basedir=`"$MySqlBase`"", "--datadir=`"$dataRoot`"",
        '--skip-networking', '--mysqlx=OFF', '--shared-memory', "--shared-memory-base-name=$memoryName",
        "--log-error=`"$testRoot/server.log`"")
    $serverProcess = Start-Process -FilePath $server -ArgumentList $serverArgs -PassThru -WindowStyle Hidden
    $ready = $false
    for ($attempt = 0; $attempt -lt 45; $attempt++) {
        if ($serverProcess.HasExited) { throw "Isolated MySQL exited; see $testRoot" }
        $null = 'SELECT 1;' | & $client @clientArgs 2>&1
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (!$ready) { throw "Isolated MySQL did not become ready; see $testRoot" }

    $init = Get-Content -Raw -Encoding UTF8 (Join-Path $repoRoot 'database/recruitment-init.sql')
    $init = $init.Replace('teamflow_recruitment', 'chat_upgrade')
    $null = Invoke-TestSql $init
    $null = Invoke-TestSql $init
    $freshDefinition = Get-ChatSchema
    # Recreate the schema from before image messages so all three migrations execute their DDL.
    $null = Invoke-TestSql @'
USE chat_upgrade;
DROP TABLE message_attachment, conversation_attachment;
ALTER TABLE message DROP CHECK chk_message_type, DROP COLUMN message_type;
INSERT INTO conversation (id, type, direct_user_low_id, direct_user_high_id) VALUES (71, 'DIRECT', 1, 2);
INSERT INTO conversation_member (conversation_id, user_id) VALUES (71, 1), (71, 2);
INSERT INTO message (conversation_id, sender_id, client_message_id, content) VALUES (71, 1, 'legacy', '保留中文历史');
'@
    foreach ($pass in 1..2) {
        foreach ($migration in @('20261204-conversation-attachments.sql', '20261206-message-type.sql', '20261211-attachment-object-cleanup.sql')) {
            $sql = Get-Content -Raw -Encoding UTF8 (Join-Path $repoRoot "database/migrations/$migration")
            $null = Invoke-TestSql "USE chat_upgrade;`n$sql"
            if ($pass -eq 1 -and $migration -eq '20261204-conversation-attachments.sql') {
                $null = Invoke-TestSql @'
USE chat_upgrade;
INSERT INTO conversation_attachment (conversation_id, uploader_id, client_upload_id, original_name, storage_key, content_type, sha256, size_bytes, width, height)
VALUES (71, 1, '123e4567-e89b-12d3-a456-426614174000', 'pixel.png', '123e4567-e89b-12d3-a456-426614174000.bin', 'image/png', REPEAT('a', 64), 68, 1, 1);
'@
            }
        }
        if ($freshDefinition -cne (Get-ChatSchema)) {
            throw "Full initialization and upgraded chat schemas differ on pass $pass"
        }
    }
    $preserved = Invoke-TestSql @'
USE chat_upgrade;
SELECT COUNT(*) FROM message WHERE client_message_id = 'legacy' AND content = '保留中文历史' AND message_type = 'TEXT';
SELECT COUNT(*) FROM conversation_attachment WHERE client_upload_id = '123e4567-e89b-12d3-a456-426614174000' AND object_deleted_at IS NULL;
'@
    if ($preserved -ne "1`n1") { throw 'Migration did not preserve historical metadata' }
    foreach ($assignment in @("size_bytes = 10485761", "size_bytes = 0", "width = 5001, height = 4000", "content_type = 'image/svg+xml'", "status = 'INVALID'")) {
        Assert-RejectedSql "UPDATE conversation_attachment SET $assignment;"
    }
    Assert-RejectedSql "UPDATE message SET message_type = 'image';"
    Assert-RejectedSql "UPDATE message SET message_type = 'INVALID';"
    Assert-RejectedSql "UPDATE message SET content = ' ';"
    $expired = Invoke-TestSql @'
USE chat_upgrade;
UPDATE conversation_attachment SET status = 'EXPIRED', object_deleted_at = CURRENT_TIMESTAMP;
SELECT COUNT(*) FROM conversation_attachment WHERE status = 'EXPIRED' AND object_deleted_at IS NOT NULL;
'@
    if ($expired -ne '1') { throw 'Cleanup acknowledgement was not persisted' }
    $null = Invoke-TestSql @'
USE chat_upgrade;
INSERT INTO conversation (id, type, direct_user_low_id, direct_user_high_id) VALUES (72, 'DIRECT', 1, 3);
INSERT INTO conversation_member (conversation_id, user_id) VALUES (72, 1);
INSERT INTO message (id, conversation_id, sender_id, client_message_id, content, message_type)
VALUES (81, 71, 1, 'photo', '[图片]', 'IMAGE'), (82, 72, 1, 'caption', '图文', 'MIXED');
INSERT INTO conversation_attachment (id, conversation_id, uploader_id, client_upload_id, original_name, storage_key, content_type, sha256, size_bytes, width, height)
VALUES (91, 71, 1, UUID(), 'a.png', 'a.bin', 'image/png', REPEAT('a', 64), 68, 1, 1);
'@
    $link = 'INSERT INTO message_attachment (conversation_id, message_id, attachment_id, sort_order) VALUES'
    Assert-RejectedSql "$link (71, 81, 91, 9);"
    Assert-RejectedSql "$link (72, 82, 91, 0);" 1452
    Assert-RejectedSql "$link (71, 82, 91, 0);" 1452
    $rollback = Invoke-TestSql @'
USE chat_upgrade;
START TRANSACTION;
INSERT INTO message (id, conversation_id, sender_id, client_message_id, content, message_type)
VALUES (83, 71, 1, 'rollback', '[图片]', 'IMAGE');
UPDATE conversation_attachment SET status = 'ATTACHED', attached_at = CURRENT_TIMESTAMP WHERE id = 91;
INSERT INTO message_attachment (conversation_id, message_id, attachment_id, sort_order) VALUES (71, 83, 91, 0);
ROLLBACK;
SELECT COUNT(*) FROM message WHERE id = 83;
SELECT COUNT(*) FROM message_attachment WHERE attachment_id = 91;
SELECT COUNT(*) FROM conversation_attachment WHERE id = 91 AND status = 'UPLOADED' AND attached_at IS NULL;
'@
    if ($rollback -ne "0`n0`n1") { throw 'Rolling back a send left partial data' }
    $null = Invoke-TestSql "USE chat_upgrade; UPDATE conversation_attachment SET status = 'ATTACHED', attached_at = CURRENT_TIMESTAMP WHERE id = 91; $link (71, 81, 91, 0);"
    Assert-RejectedSql "$link (71, 81, 91, 1);" 1062
    Write-Output 'PASS: initialization and migrations twice, three-table parity, legacy data, cleanup, message checks, ordering, foreign keys, rollback and unique binding.'
    Write-Output "MySQL logs and disposable data: $testRoot"
} finally {
    if ($null -ne $serverProcess -and !$serverProcess.HasExited) {
        # Stop only the isolated process created by this script. Keep its data/logs for diagnosis.
        Stop-Process -Id $serverProcess.Id
        $serverProcess.WaitForExit(10000) | Out-Null
    }
}

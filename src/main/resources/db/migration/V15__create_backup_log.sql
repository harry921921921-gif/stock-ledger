-- 備份、匯出、還原演練紀錄（spec 6 BackupLog、7.2、DR-067）。只新增，不修改、不刪除。
-- 系統紀錄：每日備份由 docker 的 backup 容器（docker/backup.sh）寫入，user_id 為 null；
-- 匯出與還原演練記下是誰做的。
CREATE TABLE backup_log (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    happened_at DATETIME     NOT NULL,
    kind        VARCHAR(20)  NOT NULL,
    result      VARCHAR(10)  NOT NULL,
    file_name   VARCHAR(255) NULL,
    note        VARCHAR(500) NULL,
    user_id     BIGINT       NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_backup_log_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_backup_log_kind CHECK (kind IN ('BACKUP', 'EXPORT', 'RESTORE_DRILL')),
    CONSTRAINT ck_backup_log_result CHECK (result IN ('SUCCESS', 'FAILURE')),
    INDEX idx_backup_log_kind (kind, happened_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

package com.sideproject.stockledger.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 備份、匯出、還原演練紀錄（spec 6 BackupLog、DR-067）。只新增。
 * 每日備份由 docker 的 backup 容器直接寫進資料表（docker/backup.sh），userId 為 null；匯出與還原演練記下是誰做的。
 */
@Entity
@Table(name = "backup_log")
public class BackupLog {

	public enum Kind {
		BACKUP, EXPORT, RESTORE_DRILL
	}

	public enum Result {
		SUCCESS, FAILURE
	}

	/** 備註最多幾個字（資料表 note VARCHAR(500)）。 */
	public static final int NOTE_MAX = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "happened_at", nullable = false, updatable = false)
	private LocalDateTime happenedAt;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20, updatable = false)
	private Kind kind;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10, updatable = false)
	private Result result;

	@Column(name = "file_name", length = 255, updatable = false)
	private String fileName;

	@Column(length = NOTE_MAX, updatable = false)
	private String note;

	@Column(name = "user_id", updatable = false)
	private Long userId;

	protected BackupLog() {
		// JPA 需要
	}

	/** 匯出或還原演練（備份由 backup 容器寫，不經過這裡）。備註空白存 null。 */
	public static BackupLog of(Kind kind, Result result, LocalDateTime at, Long userId, String fileName, String note) {
		BackupLog log = new BackupLog();
		log.kind = kind;
		log.result = result;
		log.happenedAt = at;
		log.userId = userId;
		log.fileName = fileName;
		log.note = note == null || note.isBlank() ? null : note.strip();
		return log;
	}

	public Long getId() {
		return id;
	}

	public LocalDateTime getHappenedAt() {
		return happenedAt;
	}

	public Kind getKind() {
		return kind;
	}

	public Result getResult() {
		return result;
	}

	public String getFileName() {
		return fileName;
	}

	public String getNote() {
		return note;
	}

	public Long getUserId() {
		return userId;
	}

}

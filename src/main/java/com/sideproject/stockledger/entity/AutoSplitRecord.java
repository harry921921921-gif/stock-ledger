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
 * 系統對某個使用者、某筆分割公告處理過的結果（spec 6 AutoSplitRecord、DR-072）。只新增。
 * 同一個使用者同一筆公告只有一筆，所以作廢自動記的分割以後不會再記。
 */
@Entity
@Table(name = "auto_split_record")
public class AutoSplitRecord {

	/** 原因最多幾個字（資料表 message VARCHAR(200)）。 */
	private static final int MESSAGE_MAX = 200;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false, updatable = false)
	private Long userId;

	@Column(name = "announcement_id", nullable = false, updatable = false)
	private Long announcementId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20, updatable = false)
	private AutoSplitOutcome outcome;

	@Column(name = "trade_id", updatable = false)
	private Long tradeId;

	@Column(length = MESSAGE_MAX, updatable = false)
	private String message;

	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected AutoSplitRecord() {
		// JPA 需要
	}

	public static AutoSplitRecord of(Long userId, Long announcementId, AutoSplitOutcome outcome, Long tradeId,
			String message, LocalDateTime now) {
		AutoSplitRecord r = new AutoSplitRecord();
		r.userId = userId;
		r.announcementId = announcementId;
		r.outcome = outcome;
		r.tradeId = tradeId;
		r.message = message == null || message.length() <= MESSAGE_MAX ? message : message.substring(0, MESSAGE_MAX);
		r.createdAt = now;
		return r;
	}

	public Long getId() {
		return id;
	}

	public Long getUserId() {
		return userId;
	}

	public Long getAnnouncementId() {
		return announcementId;
	}

	public AutoSplitOutcome getOutcome() {
		return outcome;
	}

	public Long getTradeId() {
		return tradeId;
	}

	public String getMessage() {
		return message;
	}

	public LocalDateTime getCreatedAt() {
		return createdAt;
	}

}

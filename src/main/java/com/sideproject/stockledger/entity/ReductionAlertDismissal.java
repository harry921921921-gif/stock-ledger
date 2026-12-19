package com.sideproject.stockledger.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 使用者按「我已處理」關掉的減資提醒（spec 6 ReductionAlertDismissal、DR-105）。只新增。 */
@Entity
@Table(name = "reduction_alert_dismissal")
public class ReductionAlertDismissal {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false, updatable = false)
	private Long userId;

	@Column(name = "event_id", nullable = false, updatable = false)
	private Long eventId;

	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	protected ReductionAlertDismissal() {
		// JPA 需要
	}

	public static ReductionAlertDismissal of(Long userId, Long eventId, LocalDateTime createdAt) {
		ReductionAlertDismissal d = new ReductionAlertDismissal();
		d.userId = userId;
		d.eventId = eventId;
		d.createdAt = createdAt;
		return d;
	}

	public Long getId() {
		return id;
	}

	public Long getEventId() {
		return eventId;
	}

}

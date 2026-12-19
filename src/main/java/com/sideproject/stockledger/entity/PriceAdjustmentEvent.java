package com.sideproject.stockledger.entity;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * 歷史價格調整事件（共用資料，spec 5.7、6 PriceAdjustmentEvent，DR-101）：事件前收盤與恢復買賣參考價。
 * 由程式從證交所、櫃買中心抓；同一檔同一天同一種類只有一筆。
 */
@Entity
@Table(name = "price_adjustment_event")
public class PriceAdjustmentEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "stock_id", nullable = false, updatable = false)
	private Long stockId;

	@Column(name = "event_date", nullable = false, updatable = false)
	private LocalDate eventDate;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20, updatable = false)
	private AdjustmentKind kind;

	@Column(name = "pre_close", nullable = false, precision = 12, scale = 4)
	private BigDecimal preClose;

	@Column(name = "ref_price", nullable = false, precision = 12, scale = 4)
	private BigDecimal refPrice;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private AdjustmentSource source;

	@Column(name = "fetched_at", nullable = false)
	private LocalDateTime fetchedAt;

	protected PriceAdjustmentEvent() {
		// JPA 需要
	}

	public static PriceAdjustmentEvent of(Long stockId, LocalDate eventDate, AdjustmentKind kind, BigDecimal preClose,
			BigDecimal refPrice, AdjustmentSource source, LocalDateTime fetchedAt) {
		PriceAdjustmentEvent e = new PriceAdjustmentEvent();
		e.stockId = stockId;
		e.eventDate = eventDate;
		e.kind = kind;
		e.preClose = preClose;
		e.refPrice = refPrice;
		e.source = source;
		e.fetchedAt = fetchedAt;
		return e;
	}

	public Long getId() {
		return id;
	}

	public Long getStockId() {
		return stockId;
	}

	public LocalDate getEventDate() {
		return eventDate;
	}

	public AdjustmentKind getKind() {
		return kind;
	}

	public BigDecimal getPreClose() {
		return preClose;
	}

	public BigDecimal getRefPrice() {
		return refPrice;
	}

	public AdjustmentSource getSource() {
		return source;
	}

	public LocalDateTime getFetchedAt() {
		return fetchedAt;
	}

}

package com.sideproject.stockledger.entity;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 使用者按「不是分割」關掉的跌幅提醒（spec 6 SplitAlertDismissal、DR-072）。只新增。 */
@Entity
@Table(name = "split_alert_dismissal")
public class SplitAlertDismissal {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false, updatable = false)
	private Long userId;

	@Column(name = "stock_id", nullable = false, updatable = false)
	private Long stockId;

	@Column(name = "trade_date", nullable = false, updatable = false)
	private LocalDate tradeDate;

	protected SplitAlertDismissal() {
		// JPA 需要
	}

	public static SplitAlertDismissal of(Long userId, Long stockId, LocalDate tradeDate) {
		SplitAlertDismissal d = new SplitAlertDismissal();
		d.userId = userId;
		d.stockId = stockId;
		d.tradeDate = tradeDate;
		return d;
	}

	public Long getId() {
		return id;
	}

	public Long getStockId() {
		return stockId;
	}

	public LocalDate getTradeDate() {
		return tradeDate;
	}

}

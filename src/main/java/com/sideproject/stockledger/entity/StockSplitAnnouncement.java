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
 * 分割與面額變更公告（共用資料，spec 6 StockSplitAnnouncement、7.1-7、DR-072）。由排程從證交所、櫃買中心抓。
 * 比例是「分割後股數 ÷ 分割前股數」；同一檔同一個恢復買賣日只有一筆。
 */
@Entity
@Table(name = "stock_split_announcement")
public class StockSplitAnnouncement {

	public static final String SOURCE_TWSE_ETF = "TWSE_ETF";
	public static final String SOURCE_TWSE_PAR = "TWSE_PAR";
	public static final String SOURCE_TPEX_ETF = "TPEX_ETF";

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "stock_id", nullable = false, updatable = false)
	private Long stockId;

	@Column(name = "halt_date")
	private LocalDate haltDate;

	@Column(name = "resume_date", nullable = false, updatable = false)
	private LocalDate resumeDate;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private SplitKind kind;

	@Column(nullable = false, precision = 19, scale = 8)
	private BigDecimal ratio;

	@Column(name = "ratio_from_prices", nullable = false)
	private boolean ratioFromPrices;

	@Column(nullable = false, length = 20)
	private String source;

	@Column(name = "fetched_at", nullable = false)
	private LocalDateTime fetchedAt;

	protected StockSplitAnnouncement() {
		// JPA 需要
	}

	public static StockSplitAnnouncement of(Long stockId, LocalDate haltDate, LocalDate resumeDate, SplitKind kind,
			BigDecimal ratio, boolean ratioFromPrices, String source, LocalDateTime fetchedAt) {
		StockSplitAnnouncement a = new StockSplitAnnouncement();
		a.stockId = stockId;
		a.resumeDate = resumeDate;
		a.apply(haltDate, kind, ratio, ratioFromPrices, source, fetchedAt);
		return a;
	}

	/** 拿到預告表（比例是公告上的）時，取代原本用價格算的那筆。 */
	public void replaceComputed(LocalDate haltDate, SplitKind kind, BigDecimal ratio, String source,
			LocalDateTime fetchedAt) {
		apply(haltDate, kind, ratio, false, source, fetchedAt);
	}

	private void apply(LocalDate haltDate, SplitKind kind, BigDecimal ratio, boolean ratioFromPrices, String source,
			LocalDateTime fetchedAt) {
		this.haltDate = haltDate;
		this.kind = kind;
		this.ratio = ratio;
		this.ratioFromPrices = ratioFromPrices;
		this.source = source;
		this.fetchedAt = fetchedAt;
	}

	/** 公告來自哪裡（給提醒文字用）。 */
	public String sourceLabel() {
		return SOURCE_TPEX_ETF.equals(source) ? "櫃買中心" : "證交所";
	}

	public Long getId() {
		return id;
	}

	public Long getStockId() {
		return stockId;
	}

	public LocalDate getHaltDate() {
		return haltDate;
	}

	public LocalDate getResumeDate() {
		return resumeDate;
	}

	public SplitKind getKind() {
		return kind;
	}

	public BigDecimal getRatio() {
		return ratio;
	}

	public boolean isRatioFromPrices() {
		return ratioFromPrices;
	}

	public String getSource() {
		return source;
	}

	public LocalDateTime getFetchedAt() {
		return fetchedAt;
	}

}

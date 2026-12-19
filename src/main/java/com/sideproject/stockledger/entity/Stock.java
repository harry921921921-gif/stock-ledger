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

/** 上市與上櫃股票清單（共用資料，spec 6 Stock）：來自證交所 STOCK_DAY_ALL 與櫃買中心收盤行情（DR-049）；年配息次數由使用者手動填。 */
@Entity
@Table(name = "stock")
public class Stock {

	/** 一般股票的面額每股 10 元。 */
	public static final BigDecimal DEFAULT_PAR_VALUE = BigDecimal.TEN;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 10, updatable = false)
	private String code;

	@Column(nullable = false, length = 50)
	private String name;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private StockKind kind;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10, updatable = false)
	private StockMarket market;

	@Column(name = "dividends_per_year")
	private Integer dividendsPerYear;

	/** 普通股每股面額（DR-097）；null＝還沒從公開資訊觀測站抓到。 */
	@Column(name = "par_value", precision = 12, scale = 4)
	private BigDecimal parValue;

	/** 成立後第一個有成交的日子（報酬計算機的起點，DR-101）；NULL＝還沒找過。 */
	@Column(name = "first_trade_date")
	private LocalDate firstTradeDate;

	@Column(name = "updated_at", nullable = false)
	private LocalDateTime updatedAt;

	protected Stock() {
		// JPA 需要
	}

	public static Stock create(String code, String name, LocalDateTime now) {
		return create(code, name, StockMarket.TWSE, now);
	}

	/** 上櫃股票用 TPEX（DR-049）；市場建立後不改。 */
	public static Stock create(String code, String name, StockMarket market, LocalDateTime now) {
		Stock s = new Stock();
		s.market = market;
		s.code = code;
		s.name = name;
		s.kind = StockKind.fromCode(code);
		s.updatedAt = now;
		return s;
	}

	/** 證交所的名稱改了（例如公司改名）就更新。 */
	public void rename(String newName, LocalDateTime now) {
		if (!newName.equals(name)) {
			this.name = newName;
			this.updatedAt = now;
		}
	}

	/** 公開資訊觀測站公告的面額不一樣就更新；回傳有沒有改。 */
	public boolean updateParValue(BigDecimal value, LocalDateTime now) {
		if (value == null || value.signum() <= 0 || (parValue != null && parValue.compareTo(value) == 0)) {
			return false;
		}
		this.parValue = value;
		this.updatedAt = now;
		return true;
	}

	/** 算二代健保用的面額：抓到的實際面額，沒抓到照一般的每股 10 元（spec 4.2-5、DR-097）。 */
	public BigDecimal parValueForNhi() {
		return parValue != null ? parValue : DEFAULT_PAR_VALUE;
	}

	public BigDecimal getParValue() {
		return parValue;
	}

	public void setDividendsPerYear(Integer times, LocalDateTime now) {
		this.dividendsPerYear = times;
		this.updatedAt = now;
	}

	public Long getId() {
		return id;
	}

	public String getCode() {
		return code;
	}

	public String getName() {
		return name;
	}

	public StockKind getKind() {
		return kind;
	}

	public StockMarket getMarket() {
		return market;
	}

	public Integer getDividendsPerYear() {
		return dividendsPerYear;
	}

	public LocalDate getFirstTradeDate() {
		return firstTradeDate;
	}

	/** 由個股日成交資訊找到後存（共用資料，不改 updatedAt）。 */
	public void setFirstTradeDate(LocalDate firstTradeDate) {
		this.firstTradeDate = firstTradeDate;
	}

	public LocalDateTime getUpdatedAt() {
		return updatedAt;
	}

}

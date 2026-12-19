package com.sideproject.stockledger.entity;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 每個來源每一年的歷史價格調整事件抓到哪一天（共用資料，spec 6 PriceAdjustmentFetch、7.1-8，DR-101）。
 * 準備到一半關機時，下次只補沒完成的年份。
 */
@Entity
@Table(name = "price_adjustment_fetch")
public class PriceAdjustmentFetch {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20, updatable = false)
	private AdjustmentSource source;

	@Column(nullable = false, updatable = false)
	private int year;

	@Column(name = "fetched_through", nullable = false)
	private LocalDate fetchedThrough;

	protected PriceAdjustmentFetch() {
		// JPA 需要
	}

	public static PriceAdjustmentFetch of(AdjustmentSource source, int year, LocalDate fetchedThrough) {
		PriceAdjustmentFetch f = new PriceAdjustmentFetch();
		f.source = source;
		f.year = year;
		f.fetchedThrough = fetchedThrough;
		return f;
	}

	public void setFetchedThrough(LocalDate fetchedThrough) {
		this.fetchedThrough = fetchedThrough;
	}

	public Long getId() {
		return id;
	}

	public AdjustmentSource getSource() {
		return source;
	}

	public int getYear() {
		return year;
	}

	public LocalDate getFetchedThrough() {
		return fetchedThrough;
	}

}

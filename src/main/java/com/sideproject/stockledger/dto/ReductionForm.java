package com.sideproject.stockledger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

/**
 * 減資表單（DR-105）：恢復買賣日、代號、每 1,000 股換發幾股、每股退還現金（彌補虧損填 0）、退款進哪個帳戶（退款 0 時不用）。
 */
public record ReductionForm(
		@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
		String stockCode,
		Integer perThousand,
		BigDecimal refundPerShare,
		Long accountId) {

	public ReductionForm {
		stockCode = stockCode == null ? null : stockCode.strip().toUpperCase();
	}

}

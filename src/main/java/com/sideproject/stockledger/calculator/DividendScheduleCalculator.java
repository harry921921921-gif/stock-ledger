package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 配息資料補齊（DR-093）：從除息紀錄算一年配幾次、下次配息、最近除息，以及用金額把發放日對到除息。
 * 純 Java，不依賴 Spring。只看有現金股利（大於 0）的除息。
 */
public final class DividendScheduleCalculator {

	/** 櫃買 ETF 發放日對除息時，發放日最多比除息日晚幾天。 */
	static final int MAX_PAY_LAG_DAYS = 60;

	/** 一筆除息：除息日、每股現金股利（可為 null）、發放日（可為 null）。 */
	public record ExDividend(LocalDate exDate, BigDecimal cashPerShare, LocalDate payDate) {

		boolean hasCash() {
			return cashPerShare != null && cashPerShare.signum() > 0;
		}

	}

	private DividendScheduleCalculator() {
	}

	/** 過去 12 個月（一年前那天不算、今天算）有現金股利的除息次數；沒有就是 null。 */
	public static Integer timesPerYear(List<ExDividend> dividends, LocalDate today) {
		LocalDate from = today.minusYears(1);
		long count = dividends.stream()
			.filter(d -> d.hasCash() && d.exDate().isAfter(from) && !d.exDate().isAfter(today))
			.count();
		return count == 0 ? null : (int) count;
	}

	/** 資料不滿一年：有現金股利的除息裡最早一筆在一年內，次數可能少算。 */
	public static boolean shortHistory(List<ExDividend> dividends, LocalDate today) {
		return dividends.stream()
			.filter(ExDividend::hasCash)
			.map(ExDividend::exDate)
			.min(Comparator.naturalOrder())
			.map(first -> first.isAfter(today.minusYears(1)))
			.orElse(false);
	}

	/** 下次配息：發放日在今天以後（含今天）最早的一筆。 */
	public static Optional<ExDividend> nextPayment(List<ExDividend> dividends, LocalDate today) {
		return dividends.stream()
			.filter(d -> d.hasCash() && d.payDate() != null && !d.payDate().isBefore(today))
			.min(Comparator.comparing(ExDividend::payDate));
	}

	/** 最近除息：今天以前（含）有現金股利的，新的在前，最多 limit 筆。 */
	public static List<ExDividend> recent(List<ExDividend> dividends, LocalDate today, int limit) {
		return dividends.stream()
			.filter(d -> d.hasCash() && !d.exDate().isAfter(today))
			.sorted(Comparator.comparing(ExDividend::exDate).reversed())
			.limit(limit)
			.toList();
	}

	/** 只有發放日和金額時（櫃買 ETF），找金額相同、在發放日之前 60 天內最近的除息日。 */
	public static Optional<LocalDate> matchByAmount(List<ExDividend> dividends, LocalDate payDate, BigDecimal amount) {
		LocalDate earliest = payDate.minusDays(MAX_PAY_LAG_DAYS);
		return dividends.stream()
			.filter(d -> d.hasCash() && d.cashPerShare().compareTo(amount) == 0 && d.exDate().isBefore(payDate)
					&& !d.exDate().isBefore(earliest))
			.map(ExDividend::exDate)
			.max(Comparator.naturalOrder());
	}

}

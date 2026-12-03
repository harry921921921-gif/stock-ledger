package com.sideproject.stockledger.repository;

import java.time.LocalDate;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.SplitAlertDismissal;

/** 使用者按「不是分割」關掉的跌幅提醒（DR-072）。每個查詢都帶 userId；只新增。 */
public interface SplitAlertDismissalRepository extends Repository<SplitAlertDismissal, Long> {

	SplitAlertDismissal save(SplitAlertDismissal dismissal);

	boolean existsByUserIdAndStockIdAndTradeDate(Long userId, Long stockId, LocalDate tradeDate);

}

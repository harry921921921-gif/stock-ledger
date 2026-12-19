package com.sideproject.stockledger.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.AdjustmentKind;
import com.sideproject.stockledger.entity.PriceAdjustmentEvent;

/** 歷史價格調整事件（共用資料，DR-101）。只有背景準備資料時寫入。 */
public interface PriceAdjustmentEventRepository extends Repository<PriceAdjustmentEvent, Long> {

	PriceAdjustmentEvent save(PriceAdjustmentEvent event);

	PriceAdjustmentEvent saveAndFlush(PriceAdjustmentEvent event);

	void flush();

	/** 起點之後（不含起點當天）到終點（含）的事件，照日期排。 */
	List<PriceAdjustmentEvent> findByStockIdAndEventDateAfterAndEventDateLessThanEqualOrderByEventDate(Long stockId,
			LocalDate after, LocalDate through);

	/** 某種事件在一段日期內（含頭尾）的全部，照日期排（減資提醒，DR-105）。 */
	List<PriceAdjustmentEvent> findByKindAndEventDateBetweenOrderByEventDate(AdjustmentKind kind, LocalDate from,
			LocalDate to);

	Optional<PriceAdjustmentEvent> findById(Long id);

	boolean existsByStockIdAndEventDateAndKind(Long stockId, LocalDate date, AdjustmentKind kind);

}

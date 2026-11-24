package com.sideproject.stockledger.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.StockSplitAnnouncement;

/** 分割與面額變更公告（共用資料，DR-072）。只有排程寫入。 */
public interface StockSplitAnnouncementRepository extends Repository<StockSplitAnnouncement, Long> {

	StockSplitAnnouncement save(StockSplitAnnouncement announcement);

	StockSplitAnnouncement saveAndFlush(StockSplitAnnouncement announcement);

	Optional<StockSplitAnnouncement> findById(Long id);

	Optional<StockSplitAnnouncement> findByStockIdAndResumeDate(Long stockId, LocalDate resumeDate);

	List<StockSplitAnnouncement> findByResumeDateBetweenOrderByResumeDateAscIdAsc(LocalDate from, LocalDate to);

	List<StockSplitAnnouncement> findByStockIdAndResumeDateBetween(Long stockId, LocalDate from, LocalDate to);

}

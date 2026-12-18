package com.sideproject.stockledger.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;

/** 歷史價格調整事件每個來源每一年抓到哪一天（共用資料，DR-101）。 */
public interface PriceAdjustmentFetchRepository extends Repository<PriceAdjustmentFetch, Long> {

	PriceAdjustmentFetch save(PriceAdjustmentFetch fetch);

	PriceAdjustmentFetch saveAndFlush(PriceAdjustmentFetch fetch);

	Optional<PriceAdjustmentFetch> findBySourceAndYear(AdjustmentSource source, int year);

	List<PriceAdjustmentFetch> findBySource(AdjustmentSource source);

}

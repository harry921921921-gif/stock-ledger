package com.sideproject.stockledger.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.PriceUpdateLog;

/** 股價與除權息抓取紀錄（共用資料）。只新增。 */
public interface PriceUpdateLogRepository extends Repository<PriceUpdateLog, Long> {

	PriceUpdateLog save(PriceUpdateLog log);

	List<PriceUpdateLog> findTop10ByOrderByRunAtDescIdDesc();

	/** 某一種最近的一筆（15:00 補抓看除權息上次有沒有失敗，DR-071）。 */
	Optional<PriceUpdateLog> findFirstByKindOrderByRunAtDescIdDesc(String kind);

	/** 某一種最近一次某結果（DR-093 判斷是不是第一次補抓歷史）。 */
	Optional<PriceUpdateLog> findFirstByKindAndResultOrderByRunAtDescIdDesc(String kind, String result);

}

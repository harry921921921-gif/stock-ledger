package com.sideproject.stockledger.repository;

import java.util.List;
import java.util.Set;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.sideproject.stockledger.entity.AutoSplitRecord;

/** 自動記分割的結果（DR-072）。每個查詢都帶 userId（spec 4.10-3）；只新增。 */
public interface AutoSplitRecordRepository extends Repository<AutoSplitRecord, Long> {

	AutoSplitRecord save(AutoSplitRecord record);

	AutoSplitRecord saveAndFlush(AutoSplitRecord record);

	boolean existsByUserIdAndAnnouncementId(Long userId, Long announcementId);

	List<AutoSplitRecord> findByUserIdOrderByIdAsc(Long userId);

	/** 這個使用者被系統自動記的分割交易（交易列表標「系統自動」）。 */
	@Query("select r.tradeId from AutoSplitRecord r where r.userId = :userId and r.tradeId is not null")
	Set<Long> findTradeIdsByUserId(@Param("userId") Long userId);

}

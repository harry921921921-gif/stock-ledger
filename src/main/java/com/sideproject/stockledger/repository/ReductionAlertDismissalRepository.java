package com.sideproject.stockledger.repository;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.ReductionAlertDismissal;

/** 使用者按「我已處理」關掉的減資提醒（DR-105）。每個查詢都帶 userId；只新增。 */
public interface ReductionAlertDismissalRepository extends Repository<ReductionAlertDismissal, Long> {

	ReductionAlertDismissal save(ReductionAlertDismissal dismissal);

	boolean existsByUserIdAndEventId(Long userId, Long eventId);

}

package com.sideproject.stockledger.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.repository.Repository;

import com.sideproject.stockledger.entity.BackupLog;

/**
 * 備份、匯出、還原演練紀錄（DR-067）。只新增。
 * 備份與還原演練是系統紀錄（只有管理者看，Service 檢查角色）；匯出紀錄一般使用者只查自己的（帶 userId）。
 */
public interface BackupLogRepository extends Repository<BackupLog, Long> {

	BackupLog save(BackupLog log);

	/** 某一種最近的 10 筆（管理者看備份紀錄）。 */
	List<BackupLog> findTop10ByKindOrderByHappenedAtDescIdDesc(BackupLog.Kind kind);

	/** 某一種、某個結果最近的一筆（上次成功的備份、上次演練）。 */
	Optional<BackupLog> findFirstByKindAndResultOrderByHappenedAtDescIdDesc(BackupLog.Kind kind,
			BackupLog.Result result);

	/** 這個人最近一次成功的匯出。 */
	Optional<BackupLog> findFirstByKindAndResultAndUserIdOrderByHappenedAtDescIdDesc(BackupLog.Kind kind,
			BackupLog.Result result, Long userId);

}

package com.sideproject.stockledger.dto;

import java.util.List;

/**
 * 設定頁「資料與備份」的內容（DR-067）。文字都由 DataBackupService 組好，畫面只負責顯示。
 *
 * @param lastExport   上次匯出的時間，或「還沒匯出過」
 * @param exportNotice 要提醒的話（還沒匯出過、超過一年沒有匯出）；不用提醒為 null
 * @param admin        管理者才有的備份、演練那幾塊；一般使用者為 null
 */
public record DataPage(String lastExport, String exportNotice, AdminPart admin) {

	/**
	 * @param lastBackup    上次成功的備份「時間　檔名」，或「還沒有成功的備份紀錄」
	 * @param backupNotice  超過 2 天沒有成功的備份、或從來沒有時的提醒；不用提醒為 null
	 * @param recentBackups 最近 10 次備份（新的在前，成功和失敗都列）
	 * @param lastDrill     上次還原演練「時間　備註」，或「還沒記錄過」
	 * @param drillNotice   還沒記錄過、或超過一年沒有演練時的提醒；不用提醒為 null
	 */
	public record AdminPart(String lastBackup, String backupNotice, List<Row> recentBackups, String lastDrill,
			String drillNotice) {

		public AdminPart {
			recentBackups = List.copyOf(recentBackups);
		}

	}

	/** 備份紀錄的一列：時間、結果（成功／失敗）、檔名（失敗是空字串）。 */
	public record Row(String time, String result, String fileName) {
	}

}

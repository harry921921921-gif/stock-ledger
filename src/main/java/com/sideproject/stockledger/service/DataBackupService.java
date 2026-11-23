package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.dto.DataPage;
import com.sideproject.stockledger.entity.BackupLog;
import com.sideproject.stockledger.entity.BackupLog.Kind;
import com.sideproject.stockledger.entity.BackupLog.Result;
import com.sideproject.stockledger.repository.BackupLogRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 設定頁「資料與備份」（spec 6、7.2、DR-067）：上次匯出（每個人自己的）；管理者另外看上次備份、最近的備份紀錄、
 * 上次還原演練，並可記下演練。備份本身由 docker 的 backup 容器做（docker/backup.sh 寫 backup_log）。
 */
@Service
public class DataBackupService {

	/**
	 * 超過幾天沒有成功的備份就提醒（備份每天一次，給一天彈性）。和 AppUser 的登入鎖定一樣是系統規則、不是費率，
	 * 所以不放 RateSetting。
	 */
	static final int BACKUP_STALE_DAYS = 2;

	/** spec 7.2「每年」匯出完整 CSV、「每年」演練還原：超過這麼多天提醒。 */
	static final int YEARLY_DAYS = 365;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private final BackupLogRepository logs;
	private final CurrentUser currentUser;
	private final Clock clock;

	public DataBackupService(BackupLogRepository logs, CurrentUser currentUser, Clock clock) {
		this.logs = logs;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public DataPage page() {
		LocalDateTime now = LocalDateTime.now(clock);
		Optional<BackupLog> export = logs.findFirstByKindAndResultAndUserIdOrderByHappenedAtDescIdDesc(Kind.EXPORT,
				Result.SUCCESS, currentUser.id());
		String exportNotice = export.isEmpty() ? "還沒匯出過；建議每年匯出一次，自己另外留一份"
				: olderThan(export.get(), now, YEARLY_DAYS) ? "超過一年沒有匯出了；建議每年匯出一次" : null;
		DataPage.AdminPart admin = currentUser.isAdmin() ? adminPart(now) : null;
		return new DataPage(export.map(e -> e.getHappenedAt().format(TIME)).orElse("還沒匯出過"), exportNotice, admin);
	}

	private DataPage.AdminPart adminPart(LocalDateTime now) {
		Optional<BackupLog> backup = logs.findFirstByKindAndResultOrderByHappenedAtDescIdDesc(Kind.BACKUP,
				Result.SUCCESS);
		String backupNotice = backup.isEmpty() ? "還沒有成功的備份紀錄：請確認備份容器有在跑（docker compose logs backup）"
				: olderThan(backup.get(), now, BACKUP_STALE_DAYS)
						? "超過 " + BACKUP_STALE_DAYS + " 天沒有成功的備份：請確認備份容器有在跑（docker compose logs backup）"
						: null;
		Optional<BackupLog> drill = logs.findFirstByKindAndResultOrderByHappenedAtDescIdDesc(Kind.RESTORE_DRILL,
				Result.SUCCESS);
		String drillNotice = drill.isEmpty() ? "還沒記錄過還原演練；建議每年照 docs/backup.md 演練一次"
				: olderThan(drill.get(), now, YEARLY_DAYS) ? "超過一年沒有演練還原了；建議每年演練一次" : null;
		return new DataPage.AdminPart(
				backup.map(b -> b.getHappenedAt().format(TIME) + "　" + b.getFileName()).orElse("還沒有成功的備份紀錄"),
				backupNotice,
				logs.findTop10ByKindOrderByHappenedAtDescIdDesc(Kind.BACKUP).stream()
					.map(b -> new DataPage.Row(b.getHappenedAt().format(TIME),
							b.getResult() == Result.SUCCESS ? "成功" : "失敗",
							b.getFileName() == null ? "" : b.getFileName()))
					.toList(),
				drill.map(d -> d.getHappenedAt().format(TIME) + (d.getNote() == null ? "" : "　" + d.getNote()))
					.orElse("還沒記錄過"),
				drillNotice);
	}

	/** 記下今天做過還原演練（演練本身照 docs/backup.md 手動做）。備註選填，最多 500 字。 */
	@Transactional
	@PreAuthorize("hasRole('ADMIN')")
	public void recordDrill(String note) {
		if (note != null && note.strip().length() > BackupLog.NOTE_MAX) {
			throw new IllegalArgumentException("備註最多 " + BackupLog.NOTE_MAX + " 個字");
		}
		logs.save(BackupLog.of(Kind.RESTORE_DRILL, Result.SUCCESS, LocalDateTime.now(clock), currentUser.id(), null,
				note));
	}

	private static boolean olderThan(BackupLog log, LocalDateTime now, int days) {
		return log.getHappenedAt().isBefore(now.minusDays(days));
	}

}

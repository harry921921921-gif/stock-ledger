package com.sideproject.stockledger.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.BackupLog;
import com.sideproject.stockledger.entity.BackupLog.Kind;
import com.sideproject.stockledger.entity.BackupLog.Result;

/** V15 backup_log（DR-067）：種類、結果由資料庫的 CHECK 保證；查最近一筆、最近 10 筆。 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class BackupLogRepositoryTest {

	@Autowired
	private BackupLogRepository logs;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM backup_log");
	}

	/** docker/backup.sh 寫的 SQL（系統備份，user_id 為 null）照樣能讀回來；最近一筆成功的不受之後的失敗影響。 */
	@Test
	void backupRowsWrittenLikeBackupScript() {
		jdbc.update("INSERT INTO backup_log (happened_at, kind, result, file_name) VALUES "
				+ "('2026-11-20 03:00:05', 'BACKUP', 'SUCCESS', 'stock_manager-20261120-0300.sql.gz')");
		jdbc.update("INSERT INTO backup_log (happened_at, kind, result, file_name) VALUES "
				+ "('2026-11-21 03:00:05', 'BACKUP', 'FAILURE', NULL)");

		assertThat(logs.findTop10ByKindOrderByHappenedAtDescIdDesc(Kind.BACKUP)).extracting(BackupLog::getResult)
			.containsExactly(Result.FAILURE, Result.SUCCESS);
		BackupLog ok = logs.findFirstByKindAndResultOrderByHappenedAtDescIdDesc(Kind.BACKUP, Result.SUCCESS)
			.orElseThrow();
		assertThat(ok.getFileName()).isEqualTo("stock_manager-20261120-0300.sql.gz");
		assertThat(ok.getHappenedAt()).isEqualTo(LocalDateTime.of(2026, 11, 20, 3, 0, 5));
		assertThat(ok.getUserId()).isNull();
	}

	/** 匯出紀錄記下是誰；查自己的只拿得到自己的。備註前後空白去掉、空白存 null。 */
	@Test
	void exportRowsPerUser() {
		Long user = jdbc.queryForObject("SELECT MIN(id) FROM app_user", Long.class);
		logs.save(BackupLog.of(Kind.EXPORT, Result.SUCCESS, LocalDateTime.of(2026, 11, 21, 14, 5), user,
				"stock-ledger-20261121.zip", "  "));

		BackupLog mine = logs.findFirstByKindAndResultAndUserIdOrderByHappenedAtDescIdDesc(Kind.EXPORT,
				Result.SUCCESS, user).orElseThrow();
		assertThat(mine.getNote()).isNull();
		assertThat(logs.findFirstByKindAndResultAndUserIdOrderByHappenedAtDescIdDesc(Kind.EXPORT, Result.SUCCESS,
				user + 999)).isEmpty();
	}

	@Test
	void kindAndResultChecked() {
		assertThatThrownBy(() -> jdbc.update("INSERT INTO backup_log (happened_at, kind, result) VALUES "
				+ "(NOW(), 'RESTORE', 'SUCCESS')")).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.update("INSERT INTO backup_log (happened_at, kind, result) VALUES "
				+ "(NOW(), 'BACKUP', 'OK')")).isInstanceOf(DataAccessException.class);
	}

}

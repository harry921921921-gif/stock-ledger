package com.sideproject.stockledger.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.entity.BackupLog;
import com.sideproject.stockledger.repository.BackupLogRepository;
import com.sideproject.stockledger.repository.ExportRepository;
import com.sideproject.stockledger.repository.ExportRepository.Table;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 匯出全部資料成 CSV（spec 7.2、DR-067）：一個 zip，每張表一個 CSV（{@link CsvWriter}），另附 README.txt。
 * 只匯出原始事件與設定（有 user_id 的表），不匯出算出來的數字；附上用到的股票（代號、名稱）與法定費率。
 * 股價、除權息是公開資料可以重抓，不匯出。每次匯出在 backup_log 記一筆 EXPORT。
 * 讀資料與記紀錄在同一個交易：MySQL 預設的隔離等級下，整個 zip 是同一個時間點的資料。
 */
@Service
public class DataExportService {

	/** 有 user_id 的表，照「先設定、後事件」排；新增個人資料表要加進來（DataExportServiceTest 會檢查）。 */
	public static final List<String> USER_TABLES = List.of("cash_account", "loan", "rate_setting", "recurring_item",
			"cash_movement", "cash_movement_revision", "trade", "trade_revision", "source_allocation",
			"pledge_collateral", "backup_log", "auto_split_record", "split_alert_dismissal",
			"reduction_alert_dismissal");

	/** 匯出成功的紀錄（回給 Controller 下載）。 */
	public record Export(String fileName, byte[] content) {
	}

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

	private final ExportRepository tables;
	private final BackupLogRepository logs;
	private final CurrentUser currentUser;
	private final Clock clock;

	public DataExportService(ExportRepository tables, BackupLogRepository logs, CurrentUser currentUser, Clock clock) {
		this.tables = tables;
		this.logs = logs;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/** 匯出自己的資料（每張表只有 user_id ＝ 登入者的列）。 */
	@Transactional
	public Export exportMine() {
		Long userId = currentUser.id();
		List<Entry> entries = new ArrayList<>();
		for (String table : USER_TABLES) {
			entries.add(new Entry(table, tables.rowsOf(table, userId)));
		}
		entries.add(new Entry("stock", tables.stocksUsedBy(userId)));
		entries.add(new Entry("legal_rate_setting", tables.legalRates()));
		return finish("stock-ledger-export-", entries, "你自己的資料");
	}

	/** 管理者匯出全部使用者（spec 7.2）：每張表整張、加 app_user（不含密碼雜湊）。 */
	@Transactional
	@PreAuthorize("hasRole('ADMIN')")
	public Export exportAll() {
		List<Entry> entries = new ArrayList<>();
		entries.add(new Entry("app_user", withoutColumn(tables.allRowsOf("app_user"), "password_hash")));
		for (String table : USER_TABLES) {
			entries.add(new Entry(table, tables.allRowsOf(table)));
		}
		entries.add(new Entry("stock", tables.stocksUsedBy(null)));
		entries.add(new Entry("legal_rate_setting", tables.legalRates()));
		return finish("stock-ledger-all-users-", entries, "全部使用者的資料（不含密碼）");
	}

	private Export finish(String prefix, List<Entry> entries, String scope) {
		LocalDateTime now = LocalDateTime.now(clock);
		String fileName = prefix + now.format(STAMP) + ".zip";
		byte[] zip = zip(entries, readme(now, scope));
		logs.save(BackupLog.of(BackupLog.Kind.EXPORT, BackupLog.Result.SUCCESS, now, currentUser.id(), fileName, null));
		return new Export(fileName, zip);
	}

	private record Entry(String name, Table table) {
	}

	private static byte[] zip(List<Entry> entries, String readme) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
			put(zip, "README.txt", readme);
			for (Entry e : entries) {
				StringBuilder csv = new StringBuilder(CsvWriter.BOM).append(CsvWriter.row(e.table().columns()));
				e.table().rows().forEach(r -> csv.append(CsvWriter.row(r)));
				put(zip, e.name() + ".csv", csv.toString());
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		return bytes.toByteArray();
	}

	private static void put(ZipOutputStream zip, String name, String content) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(content.getBytes(StandardCharsets.UTF_8));
		zip.closeEntry();
	}

	private static Table withoutColumn(Table t, String column) {
		int index = t.columns().indexOf(column);
		if (index < 0) {
			return t;
		}
		List<String> columns = new ArrayList<>(t.columns());
		columns.remove(index);
		List<List<Object>> rows = t.rows().stream().map(r -> {
			List<Object> copy = new ArrayList<>(r);
			copy.remove(index);
			return (List<Object>) copy;
		}).toList();
		return new Table(columns, rows);
	}

	private static String readme(LocalDateTime now, String scope) {
		return """
				台股資產帳本 匯出資料
				匯出時間：%s（台灣時間）
				範圍：%s

				每個 CSV 是資料庫的一張表，第一列是欄位名稱，用 UTF-8（Excel 可直接開）。
				各表用 id 互相對應，例如 trade.stock_id 對應 stock.csv 的 id、cash_movement.loan_id 對應 loan.csv 的 id。
				金額、股價是資料庫的原始數字（沒有千分位）；持股、餘額、報酬率等都是由這些事件推算的，所以沒有另外匯出。
				作廢的資料也在裡面（voided 欄位是 true），修改紀錄在 *_revision.csv。
				文字開頭是 = + - @ 的，前面多一個單引號（避免 Excel 當成公式執行）。
				股價、除權息是證交所與櫃買中心的公開資料，沒有匯出，需要時重新抓。
				""".formatted(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), scope);
	}

}

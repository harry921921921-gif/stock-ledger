package com.sideproject.stockledger.repository;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 匯出 CSV 用的「照表讀」（DR-067）：SELECT * 整張表，欄位直接跟著資料表，之後加欄位不用改這裡。
 * 表名只接受 Service 的固定清單（{@link #ALLOWED}），不會拼進使用者傳來的字。
 * {@link #rowsOf} 一定帶 user_id；{@link #allRowsOf} 不帶，只給管理者「匯出全部使用者」用（Service 檢查角色）。
 */
@Repository
public class ExportRepository {

	/** 能匯出的表（個人資料表＋app_user、stock）。 */
	private static final Set<String> ALLOWED = Set.of("cash_account", "cash_movement", "cash_movement_revision", "loan",
			"rate_setting", "trade", "trade_revision", "source_allocation", "pledge_collateral", "recurring_item",
			"backup_log", "auto_split_record", "split_alert_dismissal", "reduction_alert_dismissal", "app_user", "stock");

	/** 一張表：欄位名稱（照資料表順序）與每一列的值（JDBC 讀出來的型別）。 */
	public record Table(List<String> columns, List<List<Object>> rows) {
	}

	private final JdbcTemplate jdbc;

	public ExportRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 某個使用者在這張表的所有列（照 id）。 */
	public Table rowsOf(String table, Long userId) {
		return jdbc.query("SELECT * FROM " + allowed(table) + " WHERE user_id = ? ORDER BY id", ResultSetTable::read,
				userId);
	}

	/** 整張表（照 id）：管理者匯出全部使用者用。 */
	public Table allRowsOf(String table) {
		return jdbc.query("SELECT * FROM " + allowed(table) + " ORDER BY id", ResultSetTable::read);
	}

	/** 法定費率（共用資料，user_id 為 null）。 */
	public Table legalRates() {
		return jdbc.query("SELECT * FROM rate_setting WHERE user_id IS NULL ORDER BY id", ResultSetTable::read);
	}

	/** 這個使用者的交易或擔保用到的股票（代號、名稱），讓 stock_id 看得懂。userId 為 null＝所有人用到的。 */
	public Table stocksUsedBy(Long userId) {
		String where = userId == null ? "" : " WHERE user_id = ?";
		String sql = "SELECT * FROM stock WHERE id IN (SELECT stock_id FROM trade" + where
				+ ") OR id IN (SELECT stock_id FROM pledge_collateral" + where + ") ORDER BY id";
		return userId == null ? jdbc.query(sql, ResultSetTable::read) : jdbc.query(sql, ResultSetTable::read, userId, userId);
	}

	private static String allowed(String table) {
		if (!ALLOWED.contains(table)) {
			throw new IllegalArgumentException("不能匯出的表：" + table);
		}
		return table;
	}

	private static final class ResultSetTable {

		static Table read(ResultSet rs) throws SQLException {
			ResultSetMetaData meta = rs.getMetaData();
			List<String> columns = new ArrayList<>();
			for (int i = 1; i <= meta.getColumnCount(); i++) {
				columns.add(meta.getColumnLabel(i));
			}
			List<List<Object>> rows = new ArrayList<>();
			while (rs.next()) {
				List<Object> row = new ArrayList<>(columns.size());
				for (int i = 1; i <= columns.size(); i++) {
					row.add(rs.getObject(i));
				}
				rows.add(row);
			}
			return new Table(columns, rows);
		}

	}

}

package com.sideproject.stockledger.repository;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.sideproject.stockledger.TestcontainersConfig;

/** V25：反分割、減資的交易形狀與減資退款的現金異動（DR-105）。 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfig.class)
class ReverseSplitReductionSchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	private Long userId;

	private Long stockId;

	private Long accountId;

	@BeforeEach
	void setUp() {
		jdbc.update("INSERT INTO app_user (username, password_hash, display_name, role, created_at) "
				+ "VALUES ('v25-amy', 'x', 'v25-amy', 'USER', NOW())");
		userId = jdbc.queryForObject("SELECT id FROM app_user WHERE username = 'v25-amy'", Long.class);
		jdbc.update("INSERT INTO stock (code, name, kind, dividends_per_year, updated_at) "
				+ "VALUES ('2371', '大同', 'STOCK', 1, NOW())");
		stockId = jdbc.queryForObject("SELECT id FROM stock WHERE code = '2371'", Long.class);
		jdbc.update("INSERT INTO cash_account (user_id, name, type, institution, created_at) "
				+ "VALUES (?, '永豐交割帳戶', 'SETTLEMENT', '永豐金證券', NOW())", userId);
		accountId = jdbc.queryForObject("SELECT id FROM cash_account WHERE user_id = ?", Long.class, userId);
	}

	private void insertTrade(String type, Long account, String price, String amount) {
		jdbc.update("INSERT INTO trade (user_id, type, trade_date, stock_id, account_id, shares, price, amount, created_at) "
				+ "VALUES (?, ?, '2025-06-23', ?, ?, 300, ?, ?, NOW())", userId, type, stockId, account,
				price == null ? null : new java.math.BigDecimal(price), new java.math.BigDecimal(amount));
	}

	@Test
	void tradeAcceptsReverseSplitAndReduction() {
		assertThatCode(() -> insertTrade("REVERSE_SPLIT", null, null, "0")).doesNotThrowAnyException();
		assertThatCode(() -> insertTrade("CAPITAL_REDUCTION", accountId, "3", "3000")).doesNotThrowAnyException();
		assertThatCode(() -> insertTrade("CAPITAL_REDUCTION", null, "0", "0")).doesNotThrowAnyException();
	}

	@Test
	void reductionWithRefundNeedsAccount() {
		assertThatThrownBy(() -> insertTrade("CAPITAL_REDUCTION", null, "3", "3000"))
			.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertTrade("CAPITAL_REDUCTION", accountId, "0", "0"))
			.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertTrade("CAPITAL_REDUCTION", null, null, "0"))
			.isInstanceOf(DataAccessException.class);
	}

	@Test
	void cashMovementAcceptsStockReductionWithTrade() {
		insertTrade("CAPITAL_REDUCTION", accountId, "3", "3000");
		Long tradeId = jdbc.queryForObject("SELECT id FROM trade WHERE user_id = ?", Long.class, userId);
		assertThatThrownBy(() -> jdbc.update("INSERT INTO cash_movement (user_id, type, movement_date, account_id, amount, "
				+ "created_at) VALUES (?, 'STOCK_REDUCTION', '2025-06-23', ?, 3000, NOW())", userId, accountId))
			.isInstanceOf(DataAccessException.class);
		assertThatCode(() -> jdbc.update("INSERT INTO cash_movement (user_id, type, movement_date, account_id, amount, "
				+ "trade_id, created_at) VALUES (?, 'STOCK_REDUCTION', '2025-06-23', ?, 3000, ?, NOW())", userId,
				accountId, tradeId)).doesNotThrowAnyException();
	}

}

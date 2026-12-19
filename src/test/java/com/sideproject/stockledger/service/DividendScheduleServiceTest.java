package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.sideproject.stockledger.FakeTwseConfig;
import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.StockRepository;

/** 配息資料補齊（DR-093）：補歷史（第一次 2 年、之後 40 天）、補發放日、櫃買 ETF 用金額對、失敗各自記錄。 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class DividendScheduleServiceTest {

	@Autowired
	private DividendScheduleService service;

	@Autowired
	private FakeTwseConfig.FakeTwseClient twse;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	private LocalDate today;

	@BeforeEach
	void setUp() {
		clean();
		twse.resetSchedule();
		today = LocalDate.now(clock);
		LocalDateTime now = LocalDateTime.now(clock);
		stocks.save(Stock.create("0056", "元大高股息", StockMarket.TWSE, now));
		stocks.save(Stock.create("2330", "台積電", StockMarket.TWSE, now));
		stocks.save(Stock.create("00679B", "元大美債20年", StockMarket.TPEX, now));
	}

	@AfterEach
	void clean() {
		jdbc.update("DELETE FROM cash_movement_revision");
		jdbc.update("DELETE FROM cash_movement");
		jdbc.update("DELETE FROM source_allocation");
		jdbc.update("DELETE FROM trade_revision");
		jdbc.update("DELETE FROM trade");
		jdbc.update("DELETE FROM pledge_collateral");
		jdbc.update("DELETE FROM auto_split_record");
		jdbc.update("DELETE FROM stock_split_announcement");
		jdbc.update("DELETE FROM stock_price");
		jdbc.update("DELETE FROM dividend");
		jdbc.update("DELETE FROM price_update_log");
		jdbc.update("DELETE FROM stock");
	}

	private static String roc(LocalDate d) {
		return "%d年%02d月%02d日".formatted(d.getYear() - 1911, d.getMonthValue(), d.getDayOfMonth());
	}

	private static String rocSlash(LocalDate d) {
		return "%d/%02d/%02d".formatted(d.getYear() - 1911, d.getMonthValue(), d.getDayOfMonth());
	}

	/** 第一次補 2 年、一年一段；只寫清單裡已經有的股票，不新增股票。 */
	@Test
	void firstHistoryBackfillsTwoYears() {
		LocalDate ex = today.minusMonths(2);
		twse.twseHistory = """
				{"stat":"OK","fields":["資料日期","股票代號","股票名稱","權值+息值","權/息"],
				"data":[["%s","0056","元大高股息","1.070000","息"],["%s","9999","不在清單","1.0","息"]]}"""
			.formatted(roc(ex), roc(ex));

		service.refreshHistory();

		assertThat(twse.scheduleCalls).containsExactly(
				"twseHistory " + today.minusYears(2) + "~" + today.minusYears(1).minusDays(1),
				"tpexHistory " + today.minusYears(2) + "~" + today.minusYears(1).minusDays(1),
				"twseHistory " + today.minusYears(1) + "~" + today.minusDays(1),
				"tpexHistory " + today.minusYears(1) + "~" + today.minusDays(1),
				"twseHistory " + today + "~" + today, "tpexHistory " + today + "~" + today);
		// 假資料三段都回同一筆，同一檔同一天只會有一筆
		assertThat(jdbc.queryForObject("SELECT cash_per_share FROM dividend", java.math.BigDecimal.class))
			.isEqualByComparingTo("1.07");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock", Integer.class)).isEqualTo(3);

		twse.scheduleCalls.clear();
		service.refreshHistory();
		assertThat(twse.scheduleCalls).containsExactly("twseHistory " + today.minusDays(40) + "~" + today,
				"tpexHistory " + today.minusDays(40) + "~" + today);
	}

	/** 股票（MOPS）與上市 ETF（e添富）的發放日對到同一天的除息；沒有除息紀錄的照公告新增。 */
	@Test
	void payDatesFromMopsAndEtfList() {
		LocalDate ex = today.minusDays(10);
		LocalDate pay = today.plusDays(20);
		Long tsmc = jdbc.queryForObject("SELECT id FROM stock WHERE code = '2330'", Long.class);
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, updated_at) VALUES (?, ?, 5.0, NOW())", tsmc, ex);
		twse.mopsSii = FakeTwseConfig.FakeTwseClient.MOPS_EMPTY.replace("</table>",
				"<tr><td>2330</td><td>台積電</td><td>114年</td><td>%s</td><td></td><td></td><td></td><td>5.0</td><td></td><td></td><td>%s</td><td>%s</td></tr></table>"
					.formatted(rocSlash(ex), rocSlash(ex), rocSlash(pay)));
		twse.twseEtf = FakeTwseConfig.FakeTwseClient.ETF_EMPTY.replace("</table>",
				"<tr><td>0056</td><td>元大高股息</td><td>%s</td><td>%s</td><td>%s</td><td>1.72</td></tr></table>"
					.formatted(roc(ex), roc(ex), roc(pay)));

		assertThat(service.refreshPayDates()).isEqualTo(2);

		assertThat(jdbc.queryForList("SELECT s.code, d.pay_date FROM dividend d JOIN stock s ON s.id = d.stock_id ORDER BY s.code"))
			.extracting(r -> r.get("code") + " " + r.get("pay_date"))
			.containsExactly("0056 " + pay, "2330 " + pay);
		// 同樣的資料再抓一次不算有改
		assertThat(service.refreshPayDates()).isZero();
	}

	/** 普通股每股面額（DR-097）：MOPS 表格最後一欄存到股票；不寫進發放日的筆數。 */
	@Test
	void parValueFromMops() {
		twse.mopsSii = FakeTwseConfig.FakeTwseClient.MOPS_EMPTY
			.replace("<th>股票股利</th><th>現金股利</th></tr>", "<th>股票股利</th><th>現金股利</th><th>e</th><th>f</th><th>g</th><th>h</th><th>i</th><th>j</th><th>k</th><th>普通股每股面額</th></tr>")
			.replace("</table>", "<tr><td>2330</td><td>台積電</td><td>114年</td><td></td><td></td><td></td><td></td><td></td><td></td><td></td>"
					+ "<td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td>新台幣1.0000元</td></tr></table>");

		service.refreshPayDates();

		assertThat(jdbc.queryForObject("SELECT par_value FROM stock WHERE code = '2330'", BigDecimal.class))
			.isEqualByComparingTo("1");
	}

	/** 櫃買 ETF 沒有除息日：用金額對到發放日前 60 天內最近的除息；只查最近 90 天內除息、還沒有發放日的。 */
	@Test
	void tpexEtfMatchedByAmount() {
		Long bond = jdbc.queryForObject("SELECT id FROM stock WHERE code = '00679B'", Long.class);
		LocalDate ex = today.minusDays(25);
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, updated_at) VALUES (?, ?, 0.28, NOW())", bond, ex);
		jdbc.update("INSERT INTO dividend (stock_id, ex_date, cash_per_share, updated_at) VALUES (?, ?, 0.28, NOW())", bond,
				today.minusDays(200));
		LocalDate pay = today.minusDays(5);
		twse.tpexEtf.put("00679B", "{\"dividend\":[{\"date\":\"%s\",\"count\":\"0.28\"}]}"
			.formatted(pay.toString().replace('-', '/')));

		assertThat(service.refreshPayDates()).isEqualTo(1);

		assertThat(twse.scheduleCalls).contains("tpexEtf 00679B");
		assertThat(jdbc.queryForObject("SELECT pay_date FROM dividend WHERE ex_date = ?", LocalDate.class, ex)).isEqualTo(pay);
		// 已經有發放日了，下次不再查
		twse.scheduleCalls.clear();
		service.refreshPayDates();
		assertThat(twse.scheduleCalls).noneMatch(c -> c.startsWith("tpexEtf"));
	}

	/** 解析失敗（表頭變了）記一筆失敗，不丟例外、不寫錯的資料。 */
	@Test
	void failureIsLogged() {
		twse.mopsSii = "<html>維護中</html>";

		assertThat(service.refreshPayDates()).isZero();

		assertThat(jdbc.queryForObject("SELECT result FROM price_update_log WHERE kind = 'PAY_DATES'", String.class))
			.startsWith("失敗");
	}

}

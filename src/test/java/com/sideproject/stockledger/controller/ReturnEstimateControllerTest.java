package com.sideproject.stockledger.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.sideproject.stockledger.FakeTwseConfig;
import com.sideproject.stockledger.TestcontainersConfig;
import com.sideproject.stockledger.entity.AdjustmentSource;
import com.sideproject.stockledger.entity.AppUser;
import com.sideproject.stockledger.entity.PriceAdjustmentFetch;
import com.sideproject.stockledger.entity.Role;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.repository.AppUserRepository;
import com.sideproject.stockledger.repository.PriceAdjustmentFetchRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.security.AppUserDetailsService;

/** 試算頁「報酬計算機」（spec 5.7，DR-102）。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ TestcontainersConfig.class, FakeTwseConfig.class })
class ReturnEstimateControllerTest {

	private static final String URL = "/tools/return-estimate";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private AppUserRepository users;

	@Autowired
	private AppUserDetailsService userDetailsService;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private StockRepository stocks;

	@Autowired
	private PriceAdjustmentFetchRepository fetches;

	@Autowired
	private FakeTwseConfig.FakeTwseClient twse;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Clock clock;

	@BeforeEach
	void setUp() {
		clean();
		if (!users.existsByUsername("rec-amy")) {
			users.save(AppUser.create("rec-amy", encoder.encode("password123"), "rec-amy", Role.USER,
					LocalDateTime.now(clock)));
		}
		twse.tpexMonthly = "{}";
		twse.tpexFailure = null;
	}

	@AfterEach
	void clean() {
		for (String table : new String[] { "price_adjustment_event", "price_adjustment_fetch", "cash_movement_revision",
				"cash_movement", "source_allocation", "trade_revision", "trade", "pledge_collateral",
				"auto_split_record", "stock_split_announcement", "stock_price", "dividend", "price_update_log",
				"stock" }) {
			jdbc.update("DELETE FROM " + table);
		}
		twse.tpexMonthlyByMonth.clear();
		twse.monthlyByMonth.clear();
		twse.tpexMonthlyByMonth.clear();
		twse.monthlyCalls = 0;
		twse.tpexMonthlyCalls = 0;
	}

	private UserDetails amy() {
		return userDetailsService.loadUserByUsername("rec-amy");
	}

	@Test
	void requiresLogin() throws Exception {
		mvc.perform(get(URL)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
	}

	@Test
	void pageRendersWithDefaults() throws Exception {
		mvc.perform(get(URL).with(user(amy())))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("試算 · 報酬計算機")))
			.andExpect(content().string(containsString("value=\"20\"")))
			.andExpect(content().string(containsString("過去績效不代表未來。")))
			.andExpect(content().string(containsString("以上只用歷史報酬推估，不含手續費、稅與二代健保。")))
			.andExpect(content().string(containsString("href=\"/tools/return-estimate\"")));
	}

	@Test
	void projects() throws Exception {
		mvc.perform(get(URL).with(user(amy())).param("ratePercent", "10").param("years", "20").param("lump", "100000"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("672,750")))
			.andExpect(content().string(containsString("572.75%")));
	}

	@Test
	void yearsOutOfRange() throws Exception {
		mvc.perform(get(URL).with(user(amy())).param("ratePercent", "10").param("years", "51").param("lump", "100000"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("持有年數要在 1 到 50 年之間")))
			.andExpect(content().string(not(containsString("672,750"))));
	}

	@Test
	void needsAnAmount() throws Exception {
		mvc.perform(get(URL).with(user(amy())).param("ratePercent", "8").param("lump", "0").param("monthly", "0"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("單筆和定期定額至少填一個")));
	}

	@Test
	void tpexStockShowsNote() throws Exception {
		LocalDate today = LocalDate.now(clock);
		for (AdjustmentSource source : AdjustmentSource.values()) {
			if (source.yearly()) {
				for (int year = source.firstDate().getYear(); year <= today.getYear(); year++) {
					fetches.save(PriceAdjustmentFetch.of(source, year,
							year == today.getYear() ? today : LocalDate.of(year, 12, 31)));
				}
			}
			else {
				fetches.save(PriceAdjustmentFetch.of(source, today.getYear(), today));
			}
		}
		Long id = stocks.save(Stock.create("6488", "環球晶", StockMarket.TPEX, LocalDateTime.now(clock))).getId();
		jdbc.update("INSERT INTO stock_price (stock_id, trade_date, close_price) VALUES (?, ?, ?)", id, today,
				new BigDecimal("500.00"));
		twse.tpexMonthlyByMonth.put(YearMonth.of(2013, 1), """
				{"tables":[{"data":[["102/01/02","1,000","10,000","100.00","100.00","100.00","100.00","+0.00","10"]]}],"stat":"ok"}
				""");

		mvc.perform(get(URL).with(user(amy())).param("stockCode", "6488").param("action", "apply"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("6488 環球晶")))
			.andExpect(content().string(containsString("2013 年以前上市")))
			.andExpect(content().string(containsString("櫃買中心的面額變更與 ETF 反分割歷史資料沒有納入")));
	}

	@Test
	void notReadyShowsProgress() throws Exception {
		mvc.perform(get(URL).with(user(amy())))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("已完成 0 / ")));
	}

}

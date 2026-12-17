package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.service.DividendScheduleParser.PayDateNotice;

/** 配息資料補齊（DR-093）的解析；樣本取自 2026-12-17 實際回應，只留幾列。 */
class DividendScheduleParserTest {

	static final String TWSE_HISTORY = """
			{"stat":"OK","fields":["資料日期","股票代號","股票名稱","除權息前收盤價","除權息參考價","權值+息值","權/息","漲停價格"],
			"data":[["114年01月17日","0056","元大高股息","36.39","35.32","1.070000","息","38.85"],
			["114年07月10日","1234","某權息股","50.00","45.00","5.500000","權息","49.50"],
			["114年08月01日","5678","某配股","20.00","18.00","2.000000","權","19.80"]]}""";

	static final String TPEX_HISTORY = """
			{"date":"20250101~20251231","tables":[{"fields":["除權息日期","代號","名稱","除權息前收盤價","除權息參考價","權值","息值","權值+息值","權/息"],
			"data":[["114/03/17","00679B","元大美債20年         ","28.74","28.44","0.000000","0.300000","0.300000","除息"],
			["114/07/01","4109","加捷","20.00","18.50","1.000000","0.500000","1.500000","除權息"],
			["114/07/02","712345","不支援","10","9","0","1","1","除息"]]}]}""";

	static final String MOPS = """
			<table><tr><td></td></tr></table>
			<table class='hasBorder'>
			<tr><th rowspan=2>公司代號</th><th rowspan=2>公司名稱</th><th rowspan=2>股利所屬期間</th><th rowspan=2>權利分派基準日</th>
			<th colspan=3>股票股利</th><th colspan=5>現金股利</th><th rowspan=2>現金增資總股數(股)</th><th rowspan=2>現金增資認股比率(%)</th>
			<th rowspan=2>現金增資認購價(元/股)</th><th rowspan=2>參加分派總股數</th><th rowspan=2>公告日期</th><th rowspan=2>公告時間</th><th rowspan=2>普通股每股面額</th></tr>
			<tr><th>盈餘轉增資配股(元/股)</th><th>法定盈餘公積、資本公積轉增資配股(元/股)</th><th>除權交易日</th><th>盈餘分配之股東現金股利(元/股)</th>
			<th>法定盈餘公積、資本公積發放之現金(元/股)</th><th>特別股配發現金股利(元/股)</th><th>除息交易日</th><th>現金股利發放日</th></tr>
			<tr class='even'><td>2330</td><td>台積電</td><td>113年第4季</td><td>114/06/18</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
			<td>4.50002042</td><td>&nbsp;</td><td>&nbsp;</td><td>114/06/12</td><td>114/07/10</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
			<td>25,932,615,521</td><td>114/05/28</td><td>17:30:00</td><td>新台幣10.0000元</td></tr>
			<tr class='odd'><td>1101</td><td>台泥</td><td>113年</td><td>114/07/08</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
			<td>0.2</td><td>0.8</td><td>&nbsp;</td><td>114/07/02</td><td>114/07/29</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
			<td>7,531,181,742</td><td>114/06/10</td><td>09:14:14</td><td>新台幣10.0000元</td></tr>
			<tr class='even'><td>9999</td><td>只配股</td><td>113年</td><td>114/07/08</td><td>1</td><td>&nbsp;</td><td>114/07/02</td>
			<td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td>
			<td>1</td><td>114/06/10</td><td>09:14:14</td><td>新台幣10.0000元</td></tr>
			</table>""";

	static final String TWSE_ETF = """
			<table><thead><tr><th>證券代號</th><th>證券簡稱</th><th>除息交易日</th><th>收益分配基準日</th><th>收益分配發放日</th>
			<th>收益分配金額 (每1受益權益單位)</th><th>收益分配金標準 (102年度起啟用)</th><th>公告年度</th></tr></thead><tbody>
			<tr onclick="document.location = '/zh/ETFortune/etfInfo/0056';"><td>0056</td><td>元大高股息</td><td>114年10月23日</td>
			<td>114年11月01日</td><td>114年11月14日</td><td>0.866</td><td><a href="#" class="stock-detail" data-desc="說明">詳細資料</a></td><td>114</td></tr>
			<tr><td>00701</td><td>國泰股利精選30</td><td>115年01月20日</td><td>115年01月26日</td><td>115年02月12日</td><td></td><td>詳細資料</td><td>114</td></tr>
			</tbody></table>""";

	static final String TPEX_ETF = """
			{"stockNo":"00679B","name":"元大美債20年","dividend":[{"date":"2026/12/11","count":"0.28"},{"date":"2026/09/11","count":"0.28"},
			{"date":"2026/06/12","count":""}]}""";

	@Test
	void twseHistoryKeepsCashOnly() {
		assertThat(DividendScheduleParser.parseTwseHistory(TWSE_HISTORY)).singleElement().satisfies(n -> {
			assertThat(n.code()).isEqualTo("0056");
			assertThat(n.exDate()).isEqualTo(LocalDate.of(2025, 1, 17));
			assertThat(n.cashPerShare()).isEqualByComparingTo("1.07");
		});
	}

	@Test
	void twseHistoryNotOkThrows() {
		assertThatThrownBy(() -> DividendScheduleParser.parseTwseHistory("{\"stat\":\"很抱歉，沒有符合條件的資料!\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void tpexHistoryUsesCashColumn() {
		assertThat(DividendScheduleParser.parseTpexHistory(TPEX_HISTORY)).extracting(TwseParser.DividendNotice::code,
				TwseParser.DividendNotice::exDate, TwseParser.DividendNotice::cashPerShare)
			.containsExactly(org.assertj.core.groups.Tuple.tuple("00679B", LocalDate.of(2025, 3, 17), new BigDecimal("0.300000")),
					org.assertj.core.groups.Tuple.tuple("4109", LocalDate.of(2025, 7, 1), new BigDecimal("0.500000")));
	}

	/** 每股現金＝盈餘分配＋公積發放；只配股的沒有除息日，不收。 */
	@Test
	void mopsPayDates() {
		assertThat(DividendScheduleParser.parseMopsPayDates(MOPS)).containsExactly(
				new PayDateNotice("2330", LocalDate.of(2025, 6, 12), LocalDate.of(2025, 7, 10), new BigDecimal("4.50002042")),
				new PayDateNotice("1101", LocalDate.of(2025, 7, 2), LocalDate.of(2025, 7, 29), new BigDecimal("1.0")));
	}

	/** 普通股每股面額（DR-097）：最後一欄「新台幣10.0000元」→ 10；沒有這一欄就是空的。 */
	@Test
	void mopsParValues() {
		assertThat(DividendScheduleParser.parseMopsParValues(MOPS)).containsOnlyKeys("2330", "1101", "9999")
			.allSatisfy((code, par) -> assertThat(par).isEqualByComparingTo("10"));
		assertThat(DividendScheduleParser.parValue("新台幣1.0000元")).isEqualByComparingTo("1");
		assertThat(DividendScheduleParser.parValue("&nbsp;")).isNull();
		assertThat(DividendScheduleParser.parseMopsParValues(MOPS.replace("普通股每股面額", "其他"))).isEmpty();
	}

	@Test
	void mopsHeaderChangedThrows() {
		assertThatThrownBy(() -> DividendScheduleParser.parseMopsPayDates(MOPS.replace("現金股利發放日", "發放日")))
			.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("表頭");
	}

	/** 金額還沒決定（空白）也收發放日。 */
	@Test
	void twseEtfPayDates() {
		assertThat(DividendScheduleParser.parseTwseEtfPayDates(TWSE_ETF)).containsExactly(
				new PayDateNotice("0056", LocalDate.of(2025, 10, 23), LocalDate.of(2025, 11, 14), new BigDecimal("0.866")),
				new PayDateNotice("00701", LocalDate.of(2026, 1, 20), LocalDate.of(2026, 2, 12), null));
	}

	@Test
	void tpexEtfPayDatesHaveNoExDate() {
		assertThat(DividendScheduleParser.parseTpexEtfPayDates("00679B", TPEX_ETF)).containsExactly(
				new PayDateNotice("00679B", null, LocalDate.of(2026, 12, 11), new BigDecimal("0.28")),
				new PayDateNotice("00679B", null, LocalDate.of(2026, 9, 11), new BigDecimal("0.28")));
	}

}

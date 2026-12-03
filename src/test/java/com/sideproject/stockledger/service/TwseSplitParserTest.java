package com.sideproject.stockledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.entity.SplitKind;
import com.sideproject.stockledger.service.TwseParser.SplitNotice;

/** 分割與面額變更公告（DR-072）：fixture 是 2026-11-25 證交所、櫃買中心實際回傳的格式。 */
class TwseSplitParserTest {

	static final String TWSE_ETF_NOTICES = """
			{"stat":"OK","title":"ETF分割(反分割)預告表","fields":["停止買賣日期","ETF代號","名稱","分割(反分割)","恢復買賣日期","分割(反分割)比率","參考價試算","恢復買賣參考價"],
			"data":[["115/12/02","0053","元大科技市值","分割","115/12/08","8.00000000",",8.00000000","20261208,0053"]]}
			""";

	static final String TWSE_ETF_RESULTS = """
			{"stat":"OK","title":"ETF分割(反分割)恢復買賣參考價格","fields":["恢復買賣日期","ETF代號","名稱","分割(反分割)","停止買賣前收盤價格","恢復買賣參考價","漲停價格","跌停價格","開盤競價基準"],
			"data":[["115/03/31","00631L","元大台灣50正2","","443.15","20.14","24.16","16.12","20.14"],
			["115/04/22","00674R","期元大S&P黃金反1","反分割","5.18","25.90","9,999.95","0.01","25.90"],
			["115/11/17","00662","富邦NASDAQ","分割","117.80","23.56","9,999.95","0.01","23.56"],
			["115/11/18","00999","比例算不出來","分割","100.00","37.00","9,999.95","0.01","37.00"]]}
			""";

	static final String TWSE_PAR_NOTICES = """
			{"stat":"OK","title":"變更股票面額預告表","fields":["停止買賣日期","股票代號","名稱","恢復買賣日期","變更股票面額換股率","變更前面額","變更後面額","詳細資料","恢復買賣參考價","參考價試算"],
			"data":[["115/08/27","6949  ","沛爾生醫-創","115/09/07","20.00000000","10.00","0.50","6949  ,20260826","6949  ,20260827,20260907",",10.00,0.50"]]}
			""";

	static final String TPEX_ETF_NOTICES_EMPTY = """
			{"tables":[{"title":"","subtitle":"115年11月24日 ETF分割預告表","totalCount":0,"fields":["證券代號","證券名稱","停止買賣日期","ETF分割率","分割前ETF淨值","分割後ETF淨值","恢復買賣日期","恢復買賣參考價"],"data":[]}],"stat":"ok"}
			""";

	/** 櫃買中心到 2026-11-25 還沒有過 ETF 分割，日期格式沒看過：民國與西元都要能讀。 */
	static final String TPEX_ETF_NOTICES = """
			{"tables":[{"fields":["證券代號","證券名稱","停止買賣日期","ETF分割率","分割前ETF淨值","分割後ETF淨值","恢復買賣日期","恢復買賣參考價"],
			"data":[["00888B","假的上櫃ETF","115/12/02","4.00000000","40.00","10.00","2026/12/08","10.00"]]}],"stat":"ok"}
			""";

	static final String TPEX_ETF_RESULTS = """
			{"date":"20261101~20261125","tables":[{"fields":["恢復買賣日期","證券代號","證券名稱","最後交易日之收盤價格","恢復買賣開始參考價","漲停價格","跌停價格","開始交易基準價","詳細資料"],
			"data":[["115/11/20","00888B","假的上櫃ETF","40.00","10.00","11.00","9.00","10.00",""]]}],"stat":"ok"}
			""";

	@Test
	void parsesTwseEtfSplitNotices() {
		List<SplitNotice> notices = TwseParser.parseTwseEtfSplitNotices(TWSE_ETF_NOTICES);
		assertThat(notices).hasSize(1);
		SplitNotice n = notices.get(0);
		assertThat(n.code()).isEqualTo("0053");
		assertThat(n.haltDate()).isEqualTo(LocalDate.of(2026, 12, 2));
		assertThat(n.resumeDate()).isEqualTo(LocalDate.of(2026, 12, 8));
		assertThat(n.kind()).isEqualTo(SplitKind.SPLIT);
		assertThat(n.ratio()).isEqualByComparingTo("8");
		assertThat(n.ratioFromPrices()).isFalse();
	}

	@Test
	void parsesTwseEtfSplitResultsWithComputedRatio() {
		List<SplitNotice> results = TwseParser.parseTwseEtfSplitResults(TWSE_ETF_RESULTS);
		// 00999 比例離整數超過 1%，略過
		assertThat(results).extracting(SplitNotice::code).containsExactly("00631L", "00674R", "00662");
		SplitNotice etf00662 = results.get(2);
		assertThat(etf00662.resumeDate()).isEqualTo(LocalDate.of(2026, 11, 17));
		assertThat(etf00662.haltDate()).isNull();
		assertThat(etf00662.kind()).isEqualTo(SplitKind.SPLIT);
		assertThat(etf00662.ratio()).isEqualByComparingTo("5");
		assertThat(etf00662.ratioFromPrices()).isTrue();
		assertThat(results.get(0).kind()).isEqualTo(SplitKind.SPLIT);
		assertThat(results.get(0).ratio()).isEqualByComparingTo("22");
		assertThat(results.get(1).kind()).isEqualTo(SplitKind.REVERSE_SPLIT);
		assertThat(results.get(1).ratio()).isEqualByComparingTo("0.2");
	}

	@Test
	void parsesParChange() {
		SplitNotice n = TwseParser.parseTwseParChangeNotices(TWSE_PAR_NOTICES).get(0);
		assertThat(n.code()).isEqualTo("6949");
		assertThat(n.haltDate()).isEqualTo(LocalDate.of(2026, 8, 27));
		assertThat(n.resumeDate()).isEqualTo(LocalDate.of(2026, 9, 7));
		assertThat(n.kind()).isEqualTo(SplitKind.PAR_CHANGE);
		assertThat(n.ratio()).isEqualByComparingTo("20");
	}

	@Test
	void parsesTpexEtfSplitEmptyTable() {
		assertThat(TwseParser.parseTpexEtfSplitNotices(TPEX_ETF_NOTICES_EMPTY)).isEmpty();
	}

	@Test
	void parsesTpexEtfSplitRocAndWesternDates() {
		SplitNotice n = TwseParser.parseTpexEtfSplitNotices(TPEX_ETF_NOTICES).get(0);
		assertThat(n.code()).isEqualTo("00888B");
		assertThat(n.haltDate()).isEqualTo(LocalDate.of(2026, 12, 2));
		assertThat(n.resumeDate()).isEqualTo(LocalDate.of(2026, 12, 8));
		assertThat(n.ratio()).isEqualByComparingTo("4");

		SplitNotice r = TwseParser.parseTpexEtfSplitResults(TPEX_ETF_RESULTS).get(0);
		assertThat(r.resumeDate()).isEqualTo(LocalDate.of(2026, 11, 20));
		assertThat(r.ratio()).isEqualByComparingTo("4");
		assertThat(r.ratioFromPrices()).isTrue();
	}

	@Test
	void splitStatNotOkThrows() {
		assertThatThrownBy(() -> TwseParser.parseTwseEtfSplitNotices("{\"stat\":\"查詢日期大於今日\"}"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> TwseParser.parseTpexEtfSplitResults("{\"stat\":\"參數錯誤\"}"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void twseEmptyDataIsEmptyList() {
		assertThat(TwseParser.parseTwseEtfSplitNotices("{\"stat\":\"OK\",\"data\":[]}")).isEmpty();
		assertThat(TwseParser.parseTwseParChangeNotices("{\"stat\":\"OK\"}")).isEmpty();
	}

}

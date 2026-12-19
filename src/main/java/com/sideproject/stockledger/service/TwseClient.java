package com.sideproject.stockledger.service;

import java.time.LocalDate;
import java.time.YearMonth;

import com.sideproject.stockledger.entity.StockMarket;

/**
 * 證交所與櫃買中心 OpenAPI（DR-004、DR-024、DR-049）。回傳原始 JSON 字串，解析交給 TwseParser。
 * 介面讓測試換成假的資料，不會真的連網路。
 */
public interface TwseClient {

	/** 證交所網站「每日收盤行情」（MI_INDEX，全部不含權證）：最新一個交易日的上市收盤價，收盤後當天就有（DR-070，取代 OpenAPI STOCK_DAY_ALL）。 */
	String dailyQuotesJson();

	/** 同上，帶日期查過去某一天（date=YYYYMMDD）；國定假日回 stat「沒有符合條件的資料」（DR-083 開機補抓）。 */
	String dailyQuotesJson(LocalDate date);

	/** STOCK_DAY：某檔股票某個月每天的成交資訊（歷史收盤價）。 */
	String monthlyQuotesJson(String code, YearMonth month);

	/** TWT48U_ALL：上市股票除權除息預告表。 */
	String dividendNoticesJson();

	/** 櫃買中心「個股日成交資訊」：某檔上櫃股票某個月每天的收盤價（DR-049，等同證交所 STOCK_DAY）。 */
	String tpexMonthlyQuotesJson(String code, YearMonth month);

	/** 櫃買中心網站「上櫃股票每日收盤行情」（type=EW，不含權證）：今天的上櫃收盤價，收盤後當天就有（DR-070，取代 OpenAPI tpex_mainboard_daily_close_quotes）。 */
	String tpexDailyQuotesJson();

	/** 同上，帶日期查過去某一天（date=YYYY/MM/DD；格式不對會被忽略、回今天）；假日回空表（DR-083）。 */
	String tpexDailyQuotesJson(LocalDate date);

	/** 櫃買中心 tpex_exright_prepost：上櫃股票除權除息預告（DR-049）。 */
	String tpexDividendNoticesJson();

	/** 證交所網站「ETF 分割（反分割）預告表」TWTC9U（DR-072）。 */
	String twseEtfSplitNoticesJson();

	/** 證交所網站「ETF 分割（反分割）恢復買賣參考價格」TWTCAU，from～to 恢復買賣的（DR-072）。 */
	String twseEtfSplitResultsJson(LocalDate from, LocalDate to);

	/** 證交所網站「變更股票面額預告表」TWTB7U，from～to 停止買賣的（DR-072）。 */
	String twseParChangeNoticesJson(LocalDate from, LocalDate to);

	/** 櫃買中心網站「ETF 分割預告表」（DR-072）。 */
	String tpexEtfSplitNoticesJson();

	/** 櫃買中心網站「ETF 分割恢復買賣參考價」，from～to 恢復買賣的（DR-072）。 */
	String tpexEtfSplitResultsJson(LocalDate from, LocalDate to);

	// ---------- 配息資料補齊（DR-093） ----------

	/** 證交所網站「除權除息計算結果表」TWT49U，from～to 已除權除息的。 */
	String twseDividendHistoryJson(LocalDate from, LocalDate to);

	/** 櫃買中心網站「除權除息計算結果表」exDailyQ，from～to 已除權除息的。 */
	String tpexDividendHistoryJson(LocalDate from, LocalDate to);

	// ---------- 報酬計算機的歷史參考價（DR-101） ----------

	/** 證交所網站「變更股票面額恢復買賣參考價」TWTB8U，from～to 恢復買賣的。 */
	String twseParChangeResultsJson(LocalDate from, LocalDate to);

	/** 證交所網站「減資恢復買賣參考價」TWTAUU，from～to 恢復買賣的（官方只到 2011-01-01）。 */
	String twseReductionResultsJson(LocalDate from, LocalDate to);

	/** 櫃買中心網站「減資恢復買賣參考價」revivt，from～to 恢復買賣的。 */
	String tpexReductionResultsJson(LocalDate from, LocalDate to);

	/** 公開資訊觀測站「公司股利分派公告資料彙總表」t108sb27（HTML），某市場某一年（民國年）的公告。 */
	String mopsPayDatesHtml(StockMarket market, int rocYear);

	/** 證交所 ETF e添富「配息清單」（HTML），某一年（西元）全部上市 ETF。 */
	String twseEtfPayDatesHtml(int year);

	/** 櫃買 ETF 訊息中心單一 ETF 資訊（JSON，含最近幾次發放日與金額）。 */
	String tpexEtfProductJson(String code);

}

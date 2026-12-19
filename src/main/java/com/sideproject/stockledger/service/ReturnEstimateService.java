package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.sideproject.stockledger.calculator.HistoricalReturn;
import com.sideproject.stockledger.calculator.PriceAdjustment;
import com.sideproject.stockledger.calculator.Projection;
import com.sideproject.stockledger.calculator.ReturnEstimateCalculator;
import com.sideproject.stockledger.dto.AdjustmentProgress;
import com.sideproject.stockledger.dto.ProjectionForm;
import com.sideproject.stockledger.dto.ReturnEstimateView;
import com.sideproject.stockledger.dto.StockOption;
import com.sideproject.stockledger.dto.StockReturnView;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.StockKind;
import com.sideproject.stockledger.entity.StockMarket;
import com.sideproject.stockledger.entity.StockPrice;
import com.sideproject.stockledger.repository.PriceAdjustmentEventRepository;
import com.sideproject.stockledger.repository.StockPriceRepository;
import com.sideproject.stockledger.repository.StockRepository;

/**
 * 試算頁「報酬計算機」（spec 5.7，DR-101、DR-102）。只讀共用資料（股票、股價、價格調整事件），不讀任何使用者資料。
 * 不加 @Transactional：找第一個交易日可能要向官方請求，網路請求不放在資料庫交易裡。
 */
@Service
public class ReturnEstimateService {

	static final String NOT_READY = "歷史資料還在準備，完成前不能從股票帶入";

	static final String NO_PRICE = "查不到收盤價，算不出來";

	static final String UNAVAILABLE = "暫時抓不到證交所／櫃買中心的資料，請稍後再試";

	static final String BAD_NUMBER = "官方數字不是正數，算不出來";

	private final StockRepository stocks;
	private final StockPriceRepository prices;
	private final PriceAdjustmentEventRepository events;
	private final PriceAdjustmentService adjustments;
	private final FirstTradeService firstTrade;
	private final Clock clock;

	public ReturnEstimateService(StockRepository stocks, StockPriceRepository prices,
			PriceAdjustmentEventRepository events, PriceAdjustmentService adjustments, FirstTradeService firstTrade,
			Clock clock) {
		this.stocks = stocks;
		this.prices = prices;
		this.events = events;
		this.adjustments = adjustments;
		this.firstTrade = firstTrade;
		this.clock = clock;
	}

	/**
	 * 整頁：選了股票就算成立以來的報酬；按「帶入」時年化報酬率換成帶入的值；
	 * 輸入正確而且有年化報酬率、金額時才推估。
	 *
	 * @param apply 按了「帶入」
	 * @param valid 輸入沒有錯誤
	 */
	public ReturnEstimateView view(ProjectionForm form, boolean apply, boolean valid) {
		AdjustmentProgress progress = adjustments.progress();
		StockReturnView stock = form.stockCode() == null ? null : stockReturn(form.stockCode(), progress);
		BigDecimal suggested = stock == null || stock.result() == null ? null : stock.result().annualizedPercent();
		ProjectionForm shown = apply && suggested != null ? form.withRate(suggested) : form;
		Projection projection = null;
		if (valid && shown.ratePercent() != null && shown.isAmountGiven()) {
			projection = ReturnEstimateCalculator.project(shown.ratePercent(), shown.years(), zeroIfNull(shown.lump()),
					zeroIfNull(shown.monthly()));
		}
		List<StockOption> options = stocks.findAll()
			.stream()
			.sorted(Comparator.comparing(Stock::getCode))
			.map(s -> new StockOption(s.getCode(), s.getName()))
			.toList();
		return new ReturnEstimateView(progress, stock, suggested, projection, options, shown);
	}

	public StockReturnView stockReturn(String code) {
		return stockReturn(code, adjustments.progress());
	}

	private StockReturnView stockReturn(String code, AdjustmentProgress progress) {
		Optional<Stock> found = stocks.findByCode(code);
		if (found.isEmpty()) {
			return StockReturnView.problem(code, null, "股票清單裡沒有 " + code);
		}
		Stock stock = found.get();
		if (!progress.ready()) {
			return StockReturnView.problem(code, stock.getName(), NOT_READY);
		}
		LocalDate floor = dataStart(stock);
		Optional<TwseParser.DailyQuote> first;
		try {
			first = firstTrade.firstCloseOnOrAfter(code, floor);
		}
		catch (MarketDataUnavailableException ex) {
			return StockReturnView.problem(code, stock.getName(), UNAVAILABLE);
		}
		if (first.isEmpty()) {
			return StockReturnView.problem(code, stock.getName(), NO_PRICE);
		}
		LocalDate start = first.get().date();
		Optional<StockPrice> latest = prices.findLatestOnOrBefore(List.of(stock.getId()), LocalDate.now(clock))
			.stream()
			.findFirst();
		if (latest.isEmpty() || !latest.get().getTradeDate().isAfter(start)) {
			return StockReturnView.problem(code, stock.getName(), NO_PRICE);
		}
		LocalDate end = latest.get().getTradeDate();
		List<PriceAdjustment> adjustmentsInRange = events
			.findByStockIdAndEventDateAfterAndEventDateLessThanEqualOrderByEventDate(stock.getId(), start, end)
			.stream()
			.map(e -> new PriceAdjustment(e.getEventDate(), e.getPreClose(), e.getRefPrice()))
			.toList();
		HistoricalReturn result;
		try {
			result = ReturnEstimateCalculator.historical(start, first.get().close(), end, latest.get().getClosePrice(),
					adjustmentsInRange);
		}
		catch (IllegalArgumentException ex) {
			return StockReturnView.problem(code, stock.getName(), BAD_NUMBER);
		}
		String note = YearMonth.from(start).equals(YearMonth.from(floor))
				? "%d 年以前上市；官方資料最早只到 %d 年，所以從 %s 起算".formatted(floor.getYear(), floor.getYear(), start)
				: null;
		boolean tpex = stock.getMarket() == StockMarket.TPEX;
		return new StockReturnView(code, stock.getName(), stock.getKind().label(), tpex ? "上櫃" : "上市", start, end,
				periodText(start, end), result, note, tpex, null);
	}

	/**
	 * 官方最早有完整資料的日子（spec 5.7-2）：ETF（含債券 ETF）上市 2004-02-11、上櫃 2008-01-01；
	 * 一般股票是減資表的起點，上市 2011-01-01、上櫃 2013-01-01。
	 * 上市 ETF 的除權息表從 2003 年起；起點收盤價 2010 年以前用證交所每日收盤行情，它最早到 2004-02-11（DR-104）。
	 */
	static LocalDate dataStart(Stock stock) {
		boolean etf = stock.getKind() != StockKind.STOCK;
		boolean tpex = stock.getMarket() == StockMarket.TPEX;
		if (etf) {
			return tpex ? LocalDate.of(2008, 1, 1) : FirstTradeService.MI_INDEX_START;
		}
		return tpex ? LocalDate.of(2013, 1, 1) : LocalDate.of(2011, 1, 1);
	}

	/** 「23 年 5 個月」；不滿一年只寫月，不滿一個月寫天。 */
	static String periodText(LocalDate start, LocalDate end) {
		Period p = Period.between(start, end);
		if (p.getYears() == 0 && p.getMonths() == 0) {
			return p.getDays() + " 天";
		}
		if (p.getYears() == 0) {
			return p.getMonths() + " 個月";
		}
		return p.getMonths() == 0 ? p.getYears() + " 年" : p.getYears() + " 年 " + p.getMonths() + " 個月";
	}

	private static BigDecimal zeroIfNull(BigDecimal value) {
		return value == null ? BigDecimal.ZERO : value;
	}

}

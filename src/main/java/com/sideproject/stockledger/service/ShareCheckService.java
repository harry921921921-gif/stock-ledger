package com.sideproject.stockledger.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.calculator.ShareCheckCalculator;
import com.sideproject.stockledger.calculator.TradeEvent;
import com.sideproject.stockledger.dto.ShareCheck;
import com.sideproject.stockledger.entity.Stock;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.repository.DividendRepository;
import com.sideproject.stockledger.repository.StockRepository;
import com.sideproject.stockledger.repository.StockSplitAnnouncementRepository;

/**
 * 持股股數對帳（DR-092 第 4 階段）：輸入券商庫存，和帳上股數比；不一樣時列出可能漏記的配股、分割。
 * 只讀，不寫任何東西：不自動補交易（使用者 2026-12-16 決定）。
 */
@Service
public class ShareCheckService {

	/** 分割公告從多早開始看：比任何交易都早，等於全部。 */
	private static final LocalDate EARLIEST = LocalDate.of(1900, 1, 1);

	private final TradeService trades;
	private final StockRepository stocks;
	private final DividendRepository dividends;
	private final StockSplitAnnouncementRepository splits;
	private final Clock clock;

	public ShareCheckService(TradeService trades, StockRepository stocks, DividendRepository dividends,
			StockSplitAnnouncementRepository splits, Clock clock) {
		this.trades = trades;
		this.stocks = stocks;
		this.dividends = dividends;
		this.splits = splits;
		this.clock = clock;
	}

	/**
	 * @param brokerShares 券商庫存（含質押中的），0 以上的整數
	 * @throws TradeValidationException 股數沒填或是負數、股票代號不存在
	 */
	@Transactional(readOnly = true)
	public ShareCheck check(String code, Long brokerShares) {
		if (brokerShares == null || brokerShares < 0) {
			throw new TradeValidationException("請填券商庫存股數（0 以上的整數，質押中的要加回去）");
		}
		Stock stock = stocks.findByCode(code == null ? "" : code.strip())
			.orElseThrow(() -> new TradeValidationException("找不到這檔股票"));
		LocalDate today = LocalDate.now(clock);
		List<TradeEvent> events = trades.listMine().stream()
			.map(t -> new TradeEvent(t.getId(), t.getType(), t.getTradeDate(), t.getStockId(), t.getShares(),
					t.getAmount(), Map.of()))
			.toList();
		List<ShareCheckCalculator.StockDividend> stockDividends = dividends
			.findByStockIdInOrderByExDateDesc(Set.of(stock.getId())).stream()
			.filter(d -> d.getStockRatio() != null && d.getStockRatio().signum() > 0)
			.map(d -> new ShareCheckCalculator.StockDividend(d.getExDate(), d.getStockRatio()))
			.toList();
		List<ShareCheckCalculator.Split> announced = splits
			.findByStockIdAndResumeDateBetween(stock.getId(), EARLIEST, today).stream()
			.map(a -> new ShareCheckCalculator.Split(a.getResumeDate(), a.getRatio()))
			.toList();
		ShareCheckCalculator.Result r = ShareCheckCalculator.check(events, stock.getId(), brokerShares,
				stockDividends, announced, today);
		long ledger = brokerShares - r.difference();
		List<ShareCheck.Cause> causes = r.causes().stream()
			.map(c -> new ShareCheck.Cause(c.type() == TradeType.SPLIT, c.date(),
					c.ratio() == null ? "" : c.ratio().stripTrailingZeros().toPlainString()))
			.toList();
		return new ShareCheck(stock.getId(), stock.getCode(), ledger, brokerShares, r.difference(), causes);
	}

}

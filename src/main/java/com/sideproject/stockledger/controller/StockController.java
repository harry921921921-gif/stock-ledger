package com.sideproject.stockledger.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import jakarta.servlet.http.HttpSession;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.sideproject.stockledger.dto.AllocationLine;
import com.sideproject.stockledger.dto.DividendForm;
import com.sideproject.stockledger.dto.CorporateActionResult;
import com.sideproject.stockledger.dto.VoidResult;
import com.sideproject.stockledger.dto.ReductionForm;
import com.sideproject.stockledger.dto.SplitForm;
import com.sideproject.stockledger.dto.TradeForm;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.CashAccount;
import com.sideproject.stockledger.entity.Loan;
import com.sideproject.stockledger.entity.Trade;
import com.sideproject.stockledger.entity.TradeType;
import com.sideproject.stockledger.service.AutoSplitService;
import com.sideproject.stockledger.service.CashAccountService;
import com.sideproject.stockledger.service.CashValidationException;
import com.sideproject.stockledger.service.LoanService;
import com.sideproject.stockledger.service.ShareCheckService;
import com.sideproject.stockledger.service.SplitAlertService;
import com.sideproject.stockledger.service.StockSettingService;
import com.sideproject.stockledger.service.CapitalReductionService;
import com.sideproject.stockledger.service.StockSplitService;
import com.sideproject.stockledger.service.TradeService;
import com.sideproject.stockledger.service.TradeValidationException;

/**
 * 股票頁（spec 第 3 節第 3 頁）：持股、配息提醒、最近賣出、交易紀錄；新增、修改、作廢交易；配息入帳。
 * 只負責收表單、轉頁；規則與計算都在 TradeService。故意不加 @Transactional（同 CashMovementController）。
 */
@Controller
public class StockController {

	private static final String TRADE_FORM = "stocks/trade-form";
	private static final String DIVIDEND_FORM = "stocks/dividend-form";

	private static final String SPLIT_FORM = "stocks/split-form";
	private static final String REDUCTION_FORM = "stocks/reduction-form";

	private final TradeService trades;
	private final LoanService loans;
	private final CashAccountService accounts;
	private final FormTokens tokens;
	private final StockSettingService stockSettings;
	private final StockSplitService splits;
	private final AutoSplitService autoSplits;
	private final SplitAlertService splitAlerts;
	private final ShareCheckService shareChecks;
	private final CapitalReductionService reductions;

	public StockController(TradeService trades, LoanService loans, CashAccountService accounts, FormTokens tokens,
			StockSettingService stockSettings, StockSplitService splits, AutoSplitService autoSplits, SplitAlertService splitAlerts,
			ShareCheckService shareChecks, CapitalReductionService reductions) {
		this.reductions = reductions;
		this.shareChecks = shareChecks;
		this.splitAlerts = splitAlerts;
		this.autoSplits = autoSplits;
		this.splits = splits;
		this.stockSettings = stockSettings;
		this.trades = trades;
		this.loans = loans;
		this.accounts = accounts;
		this.tokens = tokens;
	}

	@ModelAttribute("myAccounts")
	public List<CashAccount> myAccounts() {
		return accounts.listMine();
	}

	@ModelAttribute("myLoans")
	public List<Loan> myLoans() {
		return loans.listMine();
	}

	@ModelAttribute("tradeTypes")
	public TradeType[] tradeTypes() {
		// 分割只能從「股票分割」記（DR-058），一般交易表單不列
		return Arrays.stream(TradeType.values()).filter(t -> !t.isCorporateAction()).toArray(TradeType[]::new);
	}

	/** check、brokerShares：持股股數對帳（DR-092 第 4 階段），結果顯示在那一檔下面的對帳列。 */
	@GetMapping("/stocks")
	public String index(@RequestParam(required = false) String check,
			@RequestParam(required = false) String brokerShares, Model model) {
		// 先補記分割公告（DR-072），持股表才會是分割後的數字
		autoSplits.applyPending();
		model.addAttribute("view", trades.view());
		model.addAttribute("dividendRecords", trades.dividendRecords());
		if (check != null && !check.isBlank()) {
			model.addAttribute("checkCode", check.strip());
			model.addAttribute("checkInput", brokerShares);
			try {
				model.addAttribute("shareCheck", shareChecks.check(check, wholeShares(brokerShares)));
			}
			catch (TradeValidationException ex) {
				model.addAttribute("shareCheckError", ex.getMessage());
			}
		}
		return "stocks/index";
	}

	/** 打錯的、有小數的當成沒填（Service 會說「請填券商庫存股數」）。 */
	private static Long wholeShares(String text) {
		try {
			return text == null || text.isBlank() ? null : Long.valueOf(text.strip().replace(",", ""));
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	// ---------- 新增、修改、作廢交易 ----------

	@GetMapping("/stocks/trades/new")
	public String newTrade(@RequestParam(required = false) TradeType type,
			@RequestParam(required = false) String code, Model model, HttpSession session) {
		model.addAttribute("form", new TradeForm(type == null ? TradeType.BUY : type, trades.today(), code, null, null,
				null, null, null, null, emptyAllocations()));
		model.addAttribute("formToken", tokens.issue(session));
		return TRADE_FORM;
	}

	@PostMapping("/stocks/trades/new")
	public String create(@ModelAttribute("form") TradeForm form, BindingResult result,
			@RequestParam(required = false) String formToken, HttpSession session, Model model,
			RedirectAttributes redirect) {
		if (result.hasErrors()) {
			model.addAttribute("formToken", formToken);
			return TRADE_FORM;
		}
		if (!tokens.consume(session, formToken)) {
			redirect.addFlashAttribute("message", "這個表單已經送出過或已失效，沒有重複新增；請在下方確認");
			return "redirect:/stocks";
		}
		Trade saved;
		try {
			saved = trades.create(form);
		}
		catch (TradeValidationException ex) {
			tokens.restore(session, formToken);
			result.reject("invalid", ex.getMessage());
			model.addAttribute("formToken", formToken);
			return TRADE_FORM;
		}
		catch (RuntimeException ex) {
			tokens.restore(session, formToken);
			throw ex;
		}
		redirect.addFlashAttribute("message", "已新增" + saved.getType().label() + "：" + form.stockCode());
		return "redirect:/stocks";
	}

	@GetMapping("/stocks/trades/{id}/edit")
	public String edit(@PathVariable Long id, Model model) {
		TradeForm form = trades.form(id);
		model.addAttribute("form", withAllLoans(form));
		model.addAttribute("tradeId", id);
		return TRADE_FORM;
	}

	@PostMapping("/stocks/trades/{id}/edit")
	public String update(@PathVariable Long id, @ModelAttribute("form") TradeForm form, BindingResult result,
			@RequestParam(required = false) String reason, Model model, RedirectAttributes redirect) {
		trades.find(id);
		model.addAttribute("tradeId", id);
		if (result.hasErrors()) {
			return TRADE_FORM;
		}
		try {
			trades.edit(id, form, reason);
		}
		catch (TradeValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return TRADE_FORM;
		}
		redirect.addFlashAttribute("message", "已修改交易");
		return "redirect:/stocks";
	}

	@PostMapping("/stocks/trades/{id}/void")
	public String voidTrade(@PathVariable Long id, @RequestParam(required = false) String reason,
			RedirectAttributes redirect) {
		trades.find(id);
		try {
			VoidResult voided = trades.voidTrade(id, reason);
			redirect.addFlashAttribute("message", voided.collateralChanged()
					? "已作廢這筆交易；擔保股數 " + String.format("%,d", voided.collateralBefore()) + " 股還原成 "
							+ String.format("%,d", voided.collateralAfter()) + " 股，請到資金來源頁確認"
					: "已作廢這筆交易（自動記的現金異動也一起作廢）");
		}
		catch (TradeValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks";
	}


	// ---------- 用實際金額取代系統算的：配息（DR-092 第 1 階段） ----------

	@PostMapping("/stocks/dividends/{id}/actual")
	public String confirmDividend(@PathVariable Long id, @RequestParam(required = false) String amount,
			@RequestParam(required = false) ActualBasis basis, @RequestParam(required = false) String otherReason,
			RedirectAttributes redirect) {
		BigDecimal value;
		try {
			value = amount == null || amount.isBlank() ? null : new BigDecimal(amount.strip().replace(",", ""));
		}
		catch (NumberFormatException ex) {
			value = null;
		}
		try {
			trades.confirmDividend(id, value, basis, otherReason);
			redirect.addFlashAttribute("message", "已存成實際金額");
		}
		catch (CashValidationException | TradeValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks#dividend-" + id;
	}

	// ---------- 用實際金額取代系統算的：交易的手續費、證交稅（DR-092 第 2 階段） ----------

	@PostMapping("/stocks/trades/{id}/actual")
	public String confirmTradeActual(@PathVariable Long id, @RequestParam(required = false) String fee,
			@RequestParam(required = false) String tax, @RequestParam(required = false) String amount,
			@RequestParam(required = false) ActualBasis basis, @RequestParam(required = false) String otherReason,
			RedirectAttributes redirect) {
		try {
			trades.confirmTradeActual(id, number(fee), number(tax), number(amount), basis, otherReason);
			redirect.addFlashAttribute("message", "已存成實際金額");
		}
		catch (TradeValidationException | CashValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks#trade-" + id;
	}

	@PostMapping("/stocks/trades/{id}/revert")
	public String revertTradeActual(@PathVariable Long id, RedirectAttributes redirect) {
		try {
			trades.revertTradeActual(id);
			redirect.addFlashAttribute("message", "已改回系統算的金額");
		}
		catch (TradeValidationException | CashValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks#trade-" + id;
	}

	/** 空白是 null；打錯的數字也當 null（Service 會說「請填…」）。 */
	private static BigDecimal number(String text) {
		try {
			return text == null || text.isBlank() ? null : new BigDecimal(text.strip().replace(",", ""));
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	@PostMapping("/stocks/dividends/{id}/revert")
	public String revertDividend(@PathVariable Long id, RedirectAttributes redirect) {
		try {
			trades.revertDividend(id);
			redirect.addFlashAttribute("message", "已改回系統算的金額");
		}
		catch (CashValidationException | TradeValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks#dividend-" + id;
	}
	// ---------- 年配息次數（共用資料，只有管理者；StockSettingService 方法層也擋） ----------

	@PostMapping("/stocks/{code}/dividends-per-year")
	public String setDividendsPerYear(@PathVariable String code, @RequestParam(required = false) Integer times,
			RedirectAttributes redirect) {
		try {
			stockSettings.setDividendsPerYear(code, times);
			redirect.addFlashAttribute("message",
					times == null ? "已清除 " + code + " 的年配息次數" : "已設定 " + code + " 一年配息 " + times + " 次");
		}
		catch (TradeValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/stocks";
	}

	// ---------- 配息入帳 ----------

	/** 從配息提醒點進來時，帶入股票代號、預估實際入帳與二代健保。 */
	@GetMapping("/stocks/dividends/new")
	public String newDividend(@RequestParam(required = false) String code,
			@RequestParam(required = false) BigDecimal amount, @RequestParam(required = false) BigDecimal nhi,
			Model model, HttpSession session) {
		model.addAttribute("form", new DividendForm(trades.today(), null, code, amount, nhi));
		model.addAttribute("formToken", tokens.issue(session));
		return DIVIDEND_FORM;
	}

	// ---------- 股票分割（DR-058） ----------

	@GetMapping("/stocks/split")
	public String splitForm(@RequestParam(required = false) String code,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Model model,
			HttpSession session) {
		// 從分割提醒點進來會帶代號與日期（DR-072）
		model.addAttribute("form", new SplitForm(date == null ? trades.today() : date, code, null, false));
		model.addAttribute("formToken", tokens.issue(session));
		return SPLIT_FORM;
	}

	@PostMapping("/stocks/split")
	public String recordSplit(@ModelAttribute("form") SplitForm form, BindingResult result,
			@RequestParam(required = false) String formToken, HttpSession session, Model model,
			RedirectAttributes redirect) {
		if (result.hasErrors()) {
			model.addAttribute("formToken", formToken);
			return SPLIT_FORM;
		}
		if (!tokens.consume(session, formToken)) {
			redirect.addFlashAttribute("message", "這個表單已經送出過或已失效，沒有重複新增；請在下方確認");
			return "redirect:/stocks";
		}
		CorporateActionResult saved;
		try {
			saved = splits.record(form);
		}
		catch (TradeValidationException ex) {
			tokens.restore(session, formToken);
			result.reject("invalid", ex.getMessage());
			model.addAttribute("formToken", formToken);
			return SPLIT_FORM;
		}
		catch (RuntimeException ex) {
			tokens.restore(session, formToken);
			throw ex;
		}
		redirect.addFlashAttribute("message", form.reverse()
				? "已記錄反分割：" + form.stockCode() + " " + form.ratio() + " 股併一股（" + String.format("%,d", saved.sharesBefore())
						+ " 股變 " + String.format("%,d", saved.sharesAfter()) + " 股" + collateralChange(saved) + "）"
				: "已記錄分割：" + form.stockCode() + " 一股變 " + form.ratio() + " 股（增加 "
						+ String.format("%,d", saved.trade().getShares()) + " 股，擔保股數也一起乘上 " + form.ratio() + "）");
		return "redirect:/stocks";
	}

	// ---------- 減資（DR-105） ----------

	@GetMapping("/stocks/reduction")
	public String reductionForm(@RequestParam(required = false) String code,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Model model,
			HttpSession session) {
		// 從減資提醒點進來會帶代號與恢復買賣日
		model.addAttribute("form", new ReductionForm(date == null ? trades.today() : date, code, null, null, null));
		model.addAttribute("formToken", tokens.issue(session));
		return REDUCTION_FORM;
	}

	@PostMapping("/stocks/reduction")
	public String recordReduction(@ModelAttribute("form") ReductionForm form, BindingResult result,
			@RequestParam(required = false) String formToken, HttpSession session, Model model,
			RedirectAttributes redirect) {
		if (result.hasErrors()) {
			model.addAttribute("formToken", formToken);
			return REDUCTION_FORM;
		}
		if (!tokens.consume(session, formToken)) {
			redirect.addFlashAttribute("message", "這個表單已經送出過或已失效，沒有重複新增；請在下方確認");
			return "redirect:/stocks";
		}
		CorporateActionResult saved;
		try {
			saved = reductions.record(form);
		}
		catch (TradeValidationException ex) {
			tokens.restore(session, formToken);
			result.reject("invalid", ex.getMessage());
			model.addAttribute("formToken", formToken);
			return REDUCTION_FORM;
		}
		catch (RuntimeException ex) {
			tokens.restore(session, formToken);
			throw ex;
		}
		String shares = "已記錄 " + form.stockCode() + " 減資：" + String.format("%,d", saved.sharesBefore()) + " 股變 "
				+ String.format("%,d", saved.sharesAfter()) + " 股" + collateralChange(saved);
		redirect.addFlashAttribute("message", saved.accountName() == null ? shares + "，沒有退款"
				: shares + "，退款 " + String.format("%,d", saved.refund().longValueExact()) + " 元進" + saved.accountName());
		return "redirect:/stocks";
	}

	/** 減資提醒的「我已處理」（DR-105）：之後這筆減資不再提醒。 */
	@PostMapping("/stocks/reduction-alerts/dismiss")
	public String dismissReductionAlert(@RequestParam Long eventId) {
		reductions.dismissAlert(eventId);
		return "redirect:/";
	}

	/** 跌幅提醒的「不是分割」（DR-072）：之後這檔這天不再提醒。 */
	@PostMapping("/stocks/split-alerts/dismiss")
	public String dismissSplitAlert(@RequestParam String code,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, RedirectAttributes redirect) {
		try {
			splitAlerts.dismiss(code, date);
		}
		catch (TradeValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return "redirect:/";
	}

	@PostMapping("/stocks/dividends/new")
	public String recordDividend(@ModelAttribute("form") DividendForm form, BindingResult result,
			@RequestParam(required = false) String formToken, HttpSession session, Model model,
			RedirectAttributes redirect) {
		if (result.hasErrors()) {
			model.addAttribute("formToken", formToken);
			return DIVIDEND_FORM;
		}
		if (!tokens.consume(session, formToken)) {
			redirect.addFlashAttribute("message", "這個表單已經送出過或已失效，沒有重複新增；請在下方確認");
			return "redirect:/stocks";
		}
		try {
			trades.recordDividend(form);
		}
		catch (TradeValidationException ex) {
			tokens.restore(session, formToken);
			result.reject("invalid", ex.getMessage());
			model.addAttribute("formToken", formToken);
			return DIVIDEND_FORM;
		}
		catch (RuntimeException ex) {
			tokens.restore(session, formToken);
			throw ex;
		}
		redirect.addFlashAttribute("message", "已記入配息：" + form.stockCode());
		return "redirect:/stocks";
	}

	/** 每筆借款一列（金額空白），表單上逐列填「這筆借款出了多少」。 */
	private List<AllocationLine> emptyAllocations() {
		return loans.listMine().stream().map(l -> new AllocationLine(l.getId(), null)).toList();
	}

	/** 修改時：已經填過的借款帶入金額，其餘借款空白，順序跟借款清單一樣。 */
	private TradeForm withAllLoans(TradeForm form) {
		List<AllocationLine> lines = new ArrayList<>();
		for (Loan loan : loans.listMine()) {
			BigDecimal amount = form.allocations().stream()
				.filter(a -> a.loanId().equals(loan.getId()))
				.map(AllocationLine::amount)
				.findFirst()
				.orElse(null);
			lines.add(new AllocationLine(loan.getId(), amount));
		}
		return new TradeForm(form.type(), form.date(), form.stockCode(), form.accountId(), form.shares(),
				form.price(), form.fee(), form.tax(), form.amount(), lines);
	}

	/** 反分割、減資的成功訊息：有質押時寫出擔保股數前後（DR-107）；沒有質押回空字串。 */
	private static String collateralChange(CorporateActionResult saved) {
		return saved.collateralBefore() == 0 ? ""
				: "，擔保 " + String.format("%,d", saved.collateralBefore()) + " 股變 " + String.format("%,d", saved.collateralAfter()) + " 股";
	}
}

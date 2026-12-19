package com.sideproject.stockledger.controller;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.List;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.sideproject.stockledger.dto.CashMovementForm;
import com.sideproject.stockledger.dto.ItemMovements;
import com.sideproject.stockledger.dto.LoanMovementForm;
import com.sideproject.stockledger.dto.MovementRow;
import com.sideproject.stockledger.dto.MovementSearch;
import com.sideproject.stockledger.dto.OpeningForm;
import com.sideproject.stockledger.dto.ReconcileForm;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.CashAccount;
import com.sideproject.stockledger.entity.CashMovement;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.service.ActualAmountService;
import com.sideproject.stockledger.service.CashAccountService;
import com.sideproject.stockledger.service.CashMovementService;
import com.sideproject.stockledger.service.CashValidationException;
import com.sideproject.stockledger.service.TotalAssetsService;

/**
 * 現金異動的畫面（spec 4.6、4.9）：記一筆現金異動、輸入實際餘額、設定初始現金餘額、全部異動、修改與作廢。
 * 只負責收表單、轉頁；規則與計算都在 Service。故意不加 @Transactional：Service 丟出驗證錯誤時交易已經 rollback，
 * 這裡接住後只是把訊息顯示在表單上。
 */
@Controller
public class CashMovementController {

	private static final String MOVEMENT_FORM = "assets/movement-form";
	private static final String OPENING_FORM = "assets/opening-form";
	private static final String RECONCILE_FORM = "assets/reconcile-form";
	private static final String LOAN_MOVEMENT_FORM = "assets/loan-movement-form";

	private final CashMovementService movements;
	private final CashAccountService accounts;
	private final TotalAssetsService totalAssets;
	private final FormTokens tokens;
	private final ActualAmountService actualAmounts;

	public CashMovementController(CashMovementService movements, CashAccountService accounts,
			TotalAssetsService totalAssets, FormTokens tokens, ActualAmountService actualAmounts) {
		this.actualAmounts = actualAmounts;
		this.movements = movements;
		this.accounts = accounts;
		this.totalAssets = totalAssets;
		this.tokens = tokens;
	}

	@ModelAttribute("myAccounts")
	public List<CashAccount> myAccounts() {
		return accounts.listMine();
	}

	@ModelAttribute("movementTypes")
	public CashMovementType[] movementTypes() {
		return new CashMovementType[] { CashMovementType.DEPOSIT, CashMovementType.WITHDRAWAL,
				CashMovementType.TRANSFER };
	}

	// ---------- 記一筆現金異動 ----------

	@GetMapping("/assets/movements/new")
	public String newMovement(Model model, HttpSession session) {
		model.addAttribute("form", movements.newForm());
		model.addAttribute("formToken", tokens.issue(session));
		return MOVEMENT_FORM;
	}

	@PostMapping("/assets/movements/new")
	public String create(@Valid @ModelAttribute("form") CashMovementForm form, BindingResult result,
			@RequestParam(required = false) String formToken, HttpSession session, Model model,
			RedirectAttributes redirect) {
		if (result.hasErrors()) {
			// 代號還沒用掉，改正後同一個表單可以再送
			model.addAttribute("formToken", formToken);
			return MOVEMENT_FORM;
		}
		if (!tokens.consume(session, formToken)) {
			redirect.addFlashAttribute("message", "這個表單已經送出過或已失效，沒有重複記錄；請在下方確認");
			return "redirect:/assets";
		}
		try {
			movements.record(form);
		}
		catch (CashValidationException ex) {
			tokens.restore(session, formToken);
			result.reject("invalid", ex.getMessage());
			model.addAttribute("formToken", formToken);
			return MOVEMENT_FORM;
		}
		catch (RuntimeException ex) {
			// 其他錯誤（找不到帳戶、資料庫暫時出錯）也代表沒有存到：把代號還回去，使用者重送才不會被當成重複
			tokens.restore(session, formToken);
			throw ex;
		}
		redirect.addFlashAttribute("message", "已記錄" + form.type().label());
		return "redirect:/assets";
	}

	// ---------- 全部異動 ----------

	/** 依固定項目（item）或搜尋字（q）列出所有月份的結果；都沒有就依月份瀏覽。 */
	@GetMapping("/assets/movements")
	public String list(@RequestParam(required = false) String month, @RequestParam(required = false) String q,
			@RequestParam(required = false) Long item, @RequestParam(required = false) Long loan, Model model) {
		// 從固定收支頁或資金來源頁的「看紀錄」來：只列這個項目或借款產生的異動
		if (item != null || loan != null) {
			ItemMovements byItem = item != null ? totalAssets.byRecurringItem(item) : totalAssets.byLoan(loan);
			model.addAttribute("byItem", byItem);
			model.addAttribute("rows", byItem.rows());
			model.addAttribute("viewLoan", loan);
			addActuals(model, byItem.rows());
			return "assets/movements";
		}
		if (q != null && !q.isBlank()) {
			MovementSearch search = totalAssets.search(q);
			model.addAttribute("search", search);
			model.addAttribute("rows", search.rows());
			addActuals(model, search.rows());
			return "assets/movements";
		}
		YearMonth selected = parseMonth(month);
		model.addAttribute("month", selected);
		model.addAttribute("prevMonth", selected.minusMonths(1));
		model.addAttribute("nextMonth", selected.plusMonths(1));
		List<MovementRow> rows = totalAssets.movements(selected);
		model.addAttribute("rows", rows);
		addActuals(model, rows);
		return "assets/movements";
	}

	/** 配息、借款還本、借款利息並列系統算的金額，可以就地改成實際金額（DR-092 第 2 階段）。 */
	private void addActuals(Model model, List<MovementRow> rows) {
		model.addAttribute("actuals", actualAmounts.cells(rows.stream().map(MovementRow::id).toList()));
	}

	// ---------- 用實際金額取代系統算的（DR-092 第 2 階段） ----------

	/** loan：從借款的「看紀錄」來的，存好回到同一個借款的列表；否則回到那個月份。 */
	@PostMapping("/assets/movements/{id}/actual")
	public String confirmActual(@PathVariable Long id, @RequestParam(required = false) String amount,
			@RequestParam(required = false) ActualBasis basis, @RequestParam(required = false) String otherReason,
			@RequestParam(required = false) Long loan, RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		try {
			actualAmounts.confirm(id, parseAmount(amount), basis, otherReason);
			redirect.addFlashAttribute("message", "已存成實際金額");
		}
		catch (CashValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return backToList(m, loan);
	}

	@PostMapping("/assets/movements/{id}/revert")
	public String revertActual(@PathVariable Long id, @RequestParam(required = false) Long loan,
			RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		try {
			actualAmounts.revert(id);
			redirect.addFlashAttribute("message", "已改回系統算的金額");
		}
		catch (CashValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return backToList(m, loan);
	}

	/** 打錯的數字當成沒填，交給 Service 回「要是正整數」。 */
	private static BigDecimal parseAmount(String amount) {
		try {
			return amount == null || amount.isBlank() ? null : new BigDecimal(amount.strip().replace(",", ""));
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static String backToList(CashMovement m, Long loan) {
		String anchor = "#movement-" + m.getId();
		return loan != null ? "redirect:/assets/movements?loan=" + loan + anchor : redirectToMonth(m) + anchor;
	}

	// ---------- 修改與作廢 ----------

	@GetMapping("/assets/movements/{id}/edit")
	public String edit(@PathVariable Long id, Model model, RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		if (m.isVoided()) {
			redirect.addFlashAttribute("message", "這筆已經作廢，不能修改");
			return redirectToMonth(m);
		}
		model.addAttribute("movementId", id);
		return switch (m.getType()) {
			case OPENING -> {
				model.addAttribute("form", movements.openingForm(id));
				model.addAttribute("account", accounts.getMine(m.getAccountId()));
				yield OPENING_FORM;
			}
			case RECONCILE -> {
				model.addAttribute("form", movements.reconcileForm(id));
				addReconcileContext(model, m.getAccountId());
				yield RECONCILE_FORM;
			}
			case DEPOSIT, WITHDRAWAL, TRANSFER -> {
				model.addAttribute("form", movements.movementForm(id));
				yield MOVEMENT_FORM;
			}
			// 借款的撥款、還本、利息與配息只能改日期與金額
			case LOAN_DISBURSEMENT, LOAN_PRINCIPAL, LOAN_INTEREST, LOAN_FEE, DIVIDEND -> {
				model.addAttribute("form", movements.loanMovementForm(id));
				model.addAttribute("movementType", m.getType());
				yield LOAN_MOVEMENT_FORM;
			}
			// 買進、賣出股票由交易自動記：改交易
			case STOCK_BUY, STOCK_SELL -> "redirect:/stocks/trades/" + m.getTradeId() + "/edit";
			// 減資退款：減資不能修改，回股票頁那筆交易（DR-105）
			case STOCK_REDUCTION -> "redirect:/stocks#trade-" + m.getTradeId();
		};
	}

	@PostMapping("/assets/movements/{id}/edit")
	public String update(@PathVariable Long id, @Valid @ModelAttribute("form") CashMovementForm form,
			BindingResult result, @RequestParam(required = false) String reason, Model model,
			RedirectAttributes redirect) {
		// 先確認是自己的異動（別人的 → 404），表單有錯也一樣
		movements.find(id);
		model.addAttribute("movementId", id);
		model.addAttribute("reason", reason);
		if (result.hasErrors()) {
			return MOVEMENT_FORM;
		}
		try {
			CashMovement saved = movements.edit(id, form, reason);
			redirect.addFlashAttribute("message", "已修改");
			return redirectToMonth(saved);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return MOVEMENT_FORM;
		}
	}

	@PostMapping("/assets/movements/{id}/edit-opening")
	public String updateOpening(@PathVariable Long id, @Valid @ModelAttribute("form") OpeningForm form,
			BindingResult result, @RequestParam(required = false) String reason, Model model,
			RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		model.addAttribute("movementId", id);
		model.addAttribute("reason", reason);
		model.addAttribute("account", accounts.getMine(m.getAccountId()));
		if (result.hasErrors()) {
			return OPENING_FORM;
		}
		try {
			CashMovement saved = movements.editOpening(id, form, reason);
			redirect.addFlashAttribute("message", "已修改初始現金餘額");
			return redirectToMonth(saved);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return OPENING_FORM;
		}
	}

	@PostMapping("/assets/movements/{id}/edit-reconcile")
	public String updateReconcile(@PathVariable Long id, @Valid @ModelAttribute("form") ReconcileForm form,
			BindingResult result, @RequestParam(required = false) String reason, Model model,
			RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		model.addAttribute("movementId", id);
		model.addAttribute("reason", reason);
		addReconcileContext(model, m.getAccountId());
		if (result.hasErrors()) {
			return RECONCILE_FORM;
		}
		try {
			CashMovement saved = movements.editReconcile(id, form, reason);
			redirect.addFlashAttribute("message", "已修改實際餘額");
			return redirectToMonth(saved);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return RECONCILE_FORM;
		}
	}

	@PostMapping("/assets/movements/{id}/edit-loan")
	public String updateLoanMovement(@PathVariable Long id, @ModelAttribute("form") LoanMovementForm form,
			BindingResult result, @RequestParam(required = false) String reason, Model model,
			RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		model.addAttribute("movementId", id);
		model.addAttribute("movementType", m.getType());
		model.addAttribute("reason", reason);
		if (result.hasErrors()) {
			return LOAN_MOVEMENT_FORM;
		}
		try {
			CashMovement saved = movements.editLoanMovement(id, form, reason);
			redirect.addFlashAttribute("message", "已修改" + saved.getType().label());
			return redirectToMonth(saved);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return LOAN_MOVEMENT_FORM;
		}
	}

	@PostMapping("/assets/movements/{id}/void")
	public String voidMovement(@PathVariable Long id, @RequestParam(required = false) String reason,
			RedirectAttributes redirect) {
		CashMovement m = movements.find(id);
		try {
			movements.voidMovement(id, reason);
			redirect.addFlashAttribute("message", "已作廢");
		}
		catch (CashValidationException ex) {
			redirect.addFlashAttribute("message", ex.getMessage());
		}
		return redirectToMonth(m);
	}

	// ---------- 輸入實際餘額 ----------

	@GetMapping("/assets/accounts/{accountId}/reconcile")
	public String newReconcile(@PathVariable Long accountId, Model model) {
		addReconcileContext(model, accountId);
		model.addAttribute("form", new ReconcileForm(movements.today(), null));
		return RECONCILE_FORM;
	}

	@PostMapping("/assets/accounts/{accountId}/reconcile")
	public String reconcile(@PathVariable Long accountId, @Valid @ModelAttribute("form") ReconcileForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		addReconcileContext(model, accountId);
		if (result.hasErrors()) {
			return RECONCILE_FORM;
		}
		try {
			movements.reconcile(accountId, form);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return RECONCILE_FORM;
		}
		redirect.addFlashAttribute("message", "已輸入實際餘額");
		return "redirect:/assets";
	}

	// ---------- 設定初始現金餘額 ----------

	@GetMapping("/assets/accounts/{accountId}/opening")
	public String newOpening(@PathVariable Long accountId, Model model) {
		CashAccount account = accounts.getMine(accountId);
		// 已經有初始現金餘額：直接到修改畫面
		var existing = movements.findOpening(account.getId());
		if (existing.isPresent()) {
			return "redirect:/assets/movements/" + existing.get().getId() + "/edit";
		}
		model.addAttribute("account", account);
		model.addAttribute("form", new OpeningForm(movements.today(), null));
		return OPENING_FORM;
	}

	@PostMapping("/assets/accounts/{accountId}/opening")
	public String setOpening(@PathVariable Long accountId, @Valid @ModelAttribute("form") OpeningForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		model.addAttribute("account", accounts.getMine(accountId));
		if (result.hasErrors()) {
			return OPENING_FORM;
		}
		try {
			movements.setOpening(accountId, form);
		}
		catch (CashValidationException ex) {
			result.reject("invalid", ex.getMessage());
			return OPENING_FORM;
		}
		redirect.addFlashAttribute("message", "已設定初始現金餘額");
		return "redirect:/assets";
	}

	private void addReconcileContext(Model model, Long accountId) {
		model.addAttribute("account", accounts.getMine(accountId));
		model.addAttribute("systemBalance", totalAssets.systemBalance(accountId));
	}

	/** 網址上的月份格式不對（例如手動改成 abc）或超出 2000～9999 年時，顯示本月。 */
	private YearMonth parseMonth(String month) {
		if (month != null) {
			try {
				YearMonth parsed = YearMonth.parse(month);
				if (parsed.getYear() >= 2000 && parsed.getYear() <= 9999) {
					return parsed;
				}
			}
			catch (DateTimeException ex) {
				// 落到本月
			}
		}
		return YearMonth.from(movements.today());
	}

	private static String redirectToMonth(CashMovement m) {
		return "redirect:/assets/movements?month=" + YearMonth.from(m.getMovementDate());
	}

}

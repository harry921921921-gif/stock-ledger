package com.sideproject.stockledger.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sideproject.stockledger.dto.ActualCell;
import com.sideproject.stockledger.entity.ActualBasis;
import com.sideproject.stockledger.entity.CashMovement;
import com.sideproject.stockledger.entity.CashMovementType;
import com.sideproject.stockledger.repository.CashMovementRepository;
import com.sideproject.stockledger.repository.LoanRepository;
import com.sideproject.stockledger.security.CurrentUser;

/**
 * 全部異動頁的「用實際金額取代系統算的」（DR-092 第 2 階段）：配息、借款還本、借款利息並列系統算的金額，
 * 就地改成實際金額或改回系統算的。系統算的金額：配息找 {@link TradeService}，借款每期找 {@link LoanPostingService}。
 */
@Service
public class ActualAmountService {

	private final CashMovementRepository movements;
	private final LoanRepository loans;
	private final CashMovementService cashMovements;
	private final TradeService trades;
	private final LoanPostingService loanPosting;
	private final CurrentUser currentUser;
	private final Clock clock;

	public ActualAmountService(CashMovementRepository movements, LoanRepository loans,
			CashMovementService cashMovements, TradeService trades, LoanPostingService loanPosting,
			CurrentUser currentUser, Clock clock) {
		this.movements = movements;
		this.loans = loans;
		this.cashMovements = cashMovements;
		this.trades = trades;
		this.loanPosting = loanPosting;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/** 這幾筆異動裡可以改實際金額的狀態：key＝異動 id；其他類型、作廢的不在結果裡。 */
	@Transactional(readOnly = true)
	public Map<Long, ActualCell> cells(Collection<Long> movementIds) {
		if (movementIds.isEmpty()) {
			return Map.of();
		}
		List<CashMovement> editable = movements.findByUserIdAndIdIn(currentUser.id(), movementIds).stream()
			.filter(CashMovement::actualEditable)
			.toList();
		Map<Long, BigDecimal> system = systemAmounts(editable);
		Map<Long, ActualCell> result = new HashMap<>();
		for (CashMovement m : editable) {
			result.put(m.getId(), cell(m, system.get(m.getId())));
		}
		return result;
	}

	/** 改成實際金額：別人的 → NotFoundException；不能改的類型 → CashValidationException。 */
	@Transactional
	public CashMovement confirm(Long movementId, BigDecimal amount, ActualBasis basis, String otherReason) {
		return cashMovements.confirmActual(movementId, amount, basis, otherReason);
	}

	/** 改回系統算的；算不出系統算的金額（沒有除息資料、手記的還本）不能改回。 */
	@Transactional
	public CashMovement revert(Long movementId) {
		CashMovement m = movements.findByIdAndUserId(movementId, currentUser.id())
			.orElseThrow(() -> new NotFoundException("找不到這筆異動"));
		if (!m.actualEditable()) {
			throw new CashValidationException(CashMovementService.NOT_ACTUAL_EDITABLE);
		}
		BigDecimal system = systemAmounts(List.of(m)).get(m.getId());
		if (system == null) {
			throw new CashValidationException("這筆沒有系統算的金額可以改回");
		}
		return cashMovements.revertActual(movementId, system);
	}

	/** 狀態標籤：對過的「實際 · 依據」；沒對過、和系統算的一樣是「系統算」；其他（算不出來、手改過）是「還沒對過」。 */
	static ActualCell cell(CashMovement m, BigDecimal system) {
		BigDecimal difference = system == null ? null : m.getAmount().subtract(system);
		boolean same = difference != null && difference.signum() == 0;
		boolean confirmed = m.getActualBasis() != null;
		String label = confirmed ? "實際 · " + m.getActualBasis().label() : same ? "系統算" : "還沒對過";
		return new ActualCell(system, same ? null : difference, confirmed, label);
	}

	private Map<Long, BigDecimal> systemAmounts(List<CashMovement> list) {
		Map<Long, BigDecimal> result = new HashMap<>(trades.systemDividends(list));
		Set<Long> loanIds = list.stream()
			.filter(m -> m.getType() != CashMovementType.DIVIDEND && m.getLoanId() != null)
			.map(CashMovement::getLoanId)
			.collect(Collectors.toSet());
		LocalDate today = LocalDate.now(clock);
		for (Long loanId : loanIds) {
			loans.findByIdAndUserId(loanId, currentUser.id())
				.ifPresent(loan -> result.putAll(loanPosting.systemAmounts(loan, today)));
		}
		return result;
	}

}

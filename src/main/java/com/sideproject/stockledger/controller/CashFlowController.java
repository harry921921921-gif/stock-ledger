package com.sideproject.stockledger.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import com.sideproject.stockledger.service.CashFlowService;

/** 現金流頁（現金流設計文件第 7 節）：未來 12 個月實際進出帳戶的錢。只讀，數字都由 {@link CashFlowService} 算好。 */
@Controller
public class CashFlowController {

	private final CashFlowService cashFlow;

	public CashFlowController(CashFlowService cashFlow) {
		this.cashFlow = cashFlow;
	}

	@GetMapping("/cashflow")
	public String index(Model model) {
		model.addAttribute("view", cashFlow.view());
		model.addAttribute("active", "cashflow");
		return "cashflow/index";
	}

}

package com.sideproject.stockledger.controller;

import java.time.YearMonth;

import jakarta.servlet.http.HttpSession;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import com.sideproject.stockledger.security.AppUserDetails;
import com.sideproject.stockledger.security.DemoAccount;
import com.sideproject.stockledger.service.AutoSplitService;
import com.sideproject.stockledger.service.CashFlowService;
import com.sideproject.stockledger.service.OnboardingService;
import com.sideproject.stockledger.service.OverviewService;

@Controller
public class HomeController {

	private final OverviewService overview;
	private final OnboardingService onboarding;
	private final AutoSplitService autoSplits;

	private final CashFlowService cashFlow;

	private final DemoAccount demo;

	public HomeController(OverviewService overview, OnboardingService onboarding, AutoSplitService autoSplits,
			CashFlowService cashFlow, DemoAccount demo) {
		this.cashFlow = cashFlow;
		this.autoSplits = autoSplits;
		this.onboarding = onboarding;
		this.overview = overview;
		this.demo = demo;
	}

	/**
	 * 沒登入：首頁（spec 第 3 節「首頁」、DR-081），只有展示帳號的帳密從設定讀，其他文字寫在模板裡。
	 * 有登入：總覽（spec 第 3 節第 1 頁），可以用 ?month=2026-09 切換淨資產變動的月份。
	 */
	@GetMapping("/")
	public String home(@RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
			@AuthenticationPrincipal AppUserDetails user, HttpSession session, Model model) {
		if (user == null) {
			if (demo.enabled()) {
				model.addAttribute("demoUsername", demo.username());
				model.addAttribute("demoPassword", demo.password());
			}
			return "landing/index";
		}
		if (onboarding.shouldRedirectHome(session)) {
			return "redirect:" + onboarding.urlOf(onboarding.currentStep());
		}
		// 先補記分割公告（DR-072），淨資產與持股才會是分割後的數字
		autoSplits.applyPending();
		model.addAttribute("view", overview.view(month));
		// 未來 12 個月最緊的月份（現金流）；沒有任何預計進出時是 null，小卡不顯示
		model.addAttribute("tightest", cashFlow.tightestMonth().orElse(null));
		return "overview/index";
	}

	@GetMapping("/settings")
	public String settings() {
		return "settings/index";
	}

	/** 設定頁「我的期初資料」（G4，DR-089）：引導完成頁那張對帳表，連到一般頁面修改。 */
	@GetMapping("/settings/opening")
	public String opening(Model model) {
		model.addAttribute("checks", onboarding.openingChecks());
		return "settings/opening";
	}

}

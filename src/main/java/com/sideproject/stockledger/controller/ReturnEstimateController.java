package com.sideproject.stockledger.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;

import com.sideproject.stockledger.dto.ProjectionForm;
import com.sideproject.stockledger.service.ReturnEstimateService;

import jakarta.validation.Valid;

/**
 * 試算頁「報酬計算機」（spec 5.7，DR-101、DR-102）。數字都由 {@link ReturnEstimateService} 算好。
 * 用 GET：不改任何資料，網址可以存成書籤。按「帶入」送 action=apply，按「推估」送 action=project。
 */
@Controller
public class ReturnEstimateController {

	private final ReturnEstimateService service;

	public ReturnEstimateController(ReturnEstimateService service) {
		this.service = service;
	}

	@GetMapping("/tools/return-estimate")
	public String index(@Valid @ModelAttribute("form") ProjectionForm form, BindingResult result,
			@RequestParam(required = false) String action, Model model) {
		model.addAttribute("view", service.view(form, "apply".equals(action), !result.hasErrors()));
		model.addAttribute("active", "tools");
		return "tools/return-estimate";
	}

}

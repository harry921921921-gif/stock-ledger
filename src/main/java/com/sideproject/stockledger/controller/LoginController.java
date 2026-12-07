package com.sideproject.stockledger.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import com.sideproject.stockledger.security.DemoAccount;

@Controller
public class LoginController {

	private final DemoAccount demo;

	public LoginController(DemoAccount demo) {
		this.demo = demo;
	}

	/** 有設定展示帳號（只在雲端）才把帳密交給登入頁顯示，spec 7.3-5。 */
	@GetMapping("/login")
	public String login(Model model) {
		if (demo.enabled()) {
			model.addAttribute("demoUsername", demo.username());
			model.addAttribute("demoPassword", demo.password());
		}
		return "login";
	}

}

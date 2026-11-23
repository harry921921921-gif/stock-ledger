package com.sideproject.stockledger.controller;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.sideproject.stockledger.service.DataBackupService;
import com.sideproject.stockledger.service.DataExportService;

/**
 * 設定頁「資料與備份」（DR-067）。只負責畫面、下載與轉址；匯出內容、提醒、角色檢查都在 Service。
 * 匯出用 POST：每次匯出會在 backup_log 記一筆，會改資料的動作不用 GET（也才有 CSRF 保護）。
 * 管理者才能用的兩個網址在 SecurityConfig 也擋一次。
 */
@Controller
@RequestMapping("/settings/data")
public class DataController {

	private final DataBackupService backups;
	private final DataExportService exports;

	public DataController(DataBackupService backups, DataExportService exports) {
		this.backups = backups;
		this.exports = exports;
	}

	@GetMapping
	public String page(Model model) {
		model.addAttribute("page", backups.page());
		return "settings/data";
	}

	@PostMapping("/export")
	public ResponseEntity<byte[]> exportMine() {
		return download(exports.exportMine());
	}

	@PostMapping("/export-all")
	public ResponseEntity<byte[]> exportAll() {
		return download(exports.exportAll());
	}

	@PostMapping("/drill")
	public String recordDrill(@RequestParam(required = false) String note, RedirectAttributes redirect) {
		try {
			backups.recordDrill(note);
			redirect.addFlashAttribute("message", "已記下今天做過還原演練");
		}
		catch (IllegalArgumentException ex) {
			redirect.addFlashAttribute("error", ex.getMessage());
		}
		return "redirect:/settings/data";
	}

	private static ResponseEntity<byte[]> download(DataExportService.Export export) {
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType("application/zip"))
			.header(HttpHeaders.CONTENT_DISPOSITION,
					ContentDisposition.attachment().filename(export.fileName()).build().toString())
			.body(export.content());
	}

}

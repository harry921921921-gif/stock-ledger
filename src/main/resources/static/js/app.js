// 全站共用的小功能。不用前端框架（CLAUDE.md），只寫原生 JavaScript。

// 送出前確認：表單有 data-confirm（例如作廢）時先問一次；按「取消」就不送出。
// 用 capture 階段，確保它比下面「鎖住按鈕」先執行；取消時按鈕也不會被鎖住。
document.addEventListener('submit', function (event) {
	// 作廢的圖示按鈕：另有 data-reason-prompt 時，用一個對話框同時確認（data-confirm 的話）和問原因（可不填），
	// 填進表單裡隱藏的 reason；按「取消」就不送出
	var ask = event.target.dataset.reasonPrompt;
	if (ask) {
		var reason = window.prompt((event.target.dataset.confirm || '') + '\n\n' + ask, '');
		if (reason === null) {
			event.preventDefault();
			return;
		}
		var field = event.target.querySelector('input[name="reason"]');
		if (field) {
			field.value = reason;
		}
		return;
	}
	var message = event.target.dataset.confirm;
	if (message && !window.confirm(message)) {
		event.preventDefault();
	}
}, true);

// 防止連點：按下送出後立刻鎖住表單裡的按鈕，避免同一筆資料送出兩次。
// 這只是改善體驗；真正的保證在伺服器端（資料庫唯一限制 + Service 轉成「已存在」訊息）。
document.addEventListener('submit', function (event) {
	if (event.defaultPrevented) {
		return;
	}
	event.target.querySelectorAll('button[type="submit"], button:not([type])').forEach(function (button) {
		button.disabled = true;
		button.dataset.locked = 'true';
		if (button.dataset.busyText) {
			button.dataset.originalText = button.textContent;
			button.textContent = button.dataset.busyText;
		}
	});
});

// 依某個欄位的值只顯示需要的欄位：<div data-show-source="cycle" data-show-for="SEMIANNUAL YEARLY">
// 只在 #cycle 是其中之一時顯示；沒寫 data-show-source 時看 #type（記一筆現金異動）。
// 來源也可以是一組 radio（name="repaymentMethod"，看選中的那個）或 checkbox（勾了是它的 value，沒勾是空字串）。
// 隱藏的欄位同時設 disabled，表單送出時就不會帶上切換前選的舊值。
// data-show-for=">0" 表示來源是數字、大於 0 才顯示（減資的退款帳戶，DR-105）。
// 沒有 JavaScript 時所有欄位都顯示，伺服器照規則檢查。
(function () {
	var sections = document.querySelectorAll('[data-show-for]');
	if (sections.length === 0) {
		return;
	}
	function sourceName(section) {
		return section.dataset.showSource || 'type';
	}
	function sourceFields(name) {
		var byId = document.getElementById(name);
		return byId ? [byId] : Array.prototype.slice.call(document.querySelectorAll('input[name="' + name + '"]'));
	}
	function valueOf(name) {
		var fields = sourceFields(name);
		for (var i = 0; i < fields.length; i++) {
			var f = fields[i];
			if (f.type === 'radio' || f.type === 'checkbox') {
				if (f.checked) {
					return f.value;
				}
			}
			else {
				return f.value;
			}
		}
		return fields.length === 0 ? null : '';
	}
	function apply() {
		sections.forEach(function (section) {
			var value = valueOf(sourceName(section));
			if (value === null) {
				return;
			}
			var show = section.dataset.showFor === '>0' ? Number(value) > 0
				: section.dataset.showFor.split(' ').indexOf(value) >= 0;
			section.hidden = !show;
			section.querySelectorAll('input, select, textarea').forEach(function (field) {
				field.disabled = !show;
			});
		});
	}
	sections.forEach(function (section) {
		sourceFields(sourceName(section)).forEach(function (field) {
			field.addEventListener('change', apply);
			field.addEventListener('input', apply);
		});
	});
	// 按「上一頁」回來時瀏覽器會還原之前選的值，要再套用一次
	window.addEventListener('pageshow', apply);
	apply();
})();

// 按「上一頁」回到表單時，瀏覽器可能還原「按鈕已鎖住」的畫面，要解鎖才能再送出。
// 每次顯示頁面都解鎖，不只 bfcache（Firefox 從一般快取重新載入時也會還原 disabled，而且 event.persisted 是 false）。
window.addEventListener('pageshow', function () {
	document.querySelectorAll('form button[type="submit"], form button:not([type])').forEach(function (button) {
		button.disabled = false;
		delete button.dataset.locked;
		if (button.dataset.originalText) {
			button.textContent = button.dataset.originalText;
		}
	});
});

// 表格的展開列（DR-093，例如持股的配息資訊）：按 ▸ 切換 aria-controls 指到的那一列；只切換顯示，不做計算。
document.addEventListener('click', function (event) {
	var button = event.target.closest('.expand-toggle');
	if (!button) {
		return;
	}
	var row = document.getElementById(button.getAttribute('aria-controls'));
	if (!row) {
		return;
	}
	var open = row.hidden;
	row.hidden = !open;
	button.setAttribute('aria-expanded', String(open));
	// 就地修改按鈕（DR-092）用文字「✎ 改／收合」；持股表的展開用 ▸／▾
	if (button.dataset.closedText) {
		button.textContent = open ? button.dataset.openText : button.dataset.closedText;
	}
	else {
		button.textContent = open ? '▾' : '▸';
	}
	button.setAttribute('aria-label', button.getAttribute('aria-label').replace(open ? '展開' : '收合', open ? '收合' : '展開'));
});

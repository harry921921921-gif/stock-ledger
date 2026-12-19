// 首頁（spec 第 3 節「首頁」6、DR-081）：版本切換、#pro、捲動出現、註冊說明、複製展示帳號。
// 放在 <head> 不加 defer：先標記 html.js，捲動出現的區塊才不會閃一下；其餘等頁面讀完再做。
// 不用 localStorage：重新整理回到民眾版，只有網址 #pro 會打開專業版。
document.documentElement.classList.add('js');

document.addEventListener('DOMContentLoaded', () => {
	const body = document.body;

	// 捲動出現
	const reveal = new IntersectionObserver(entries => {
		for (const e of entries) {
			if (e.isIntersecting) {
				e.target.classList.add('in');
				reveal.unobserve(e.target);
			}
		}
	}, { threshold: 0.12 });
	const watch = () => document.querySelectorAll('.rv:not(.in)').forEach(el => reveal.observe(el));

	// 標語逐詞亮起：文字是模板寫死的，用 textContent 拆開再組回去
	for (const p of document.querySelectorAll('.js-words')) {
		const words = p.textContent.trim().split(/\s+/);
		p.textContent = '';
		for (const w of words) {
			const span = document.createElement('span');
			span.className = 'w';
			span.textContent = w;
			p.append(span);
		}
	}
	const words = new IntersectionObserver(entries => {
		for (const e of entries) {
			if (e.isIntersecting) {
				e.target.classList.add('on');
				words.unobserve(e.target);
			}
		}
	}, { rootMargin: '0px 0px -40% 0px' });
	document.querySelectorAll('.w').forEach(w => words.observe(w));

	// 民眾版／專業版
	const setView = (view, updateHash) => {
		body.dataset.view = view;
		document.querySelectorAll('[data-view-btn]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.viewBtn === view)));
		if (updateHash) {
			history.replaceState(null, '', view === 'pro' ? '#pro' : location.pathname + location.search);
		}
		watch();
	};
	document.querySelectorAll('[data-view-btn]').forEach(b => b.addEventListener('click', () => setView(b.dataset.viewBtn, true)));
	const fromHash = () => setView(location.hash === '#pro' ? 'pro' : 'public', false);
	window.addEventListener('hashchange', () => {
		if (location.hash === '#pro' || body.dataset.view === 'pro') {
			fromHash();
		}
	});
	fromHash();

	// 註冊說明：不開放註冊，只跳出說明（spec 4.10-2）；Esc 或點外面會關
	const signup = document.getElementById('signup-btn');
	const pop = document.getElementById('signup-pop');
	const closePop = () => {
		pop.classList.remove('open');
		signup.setAttribute('aria-expanded', 'false');
	};
	signup.addEventListener('click', e => {
		e.preventDefault();
		signup.setAttribute('aria-expanded', String(pop.classList.toggle('open')));
	});
	document.addEventListener('click', e => {
		if (!pop.contains(e.target) && !signup.contains(e.target)) {
			closePop();
		}
	});
	document.addEventListener('keydown', e => {
		if (e.key === 'Escape') {
			closePop();
		}
	});

	// 複製展示帳號（沒設定展示帳號時按鈕不存在）
	const copy = document.getElementById('copy');
	if (copy) {
		const icon = copy.querySelector('use');
		copy.addEventListener('click', async () => {
			try {
				await navigator.clipboard.writeText(copy.dataset.copy);
				icon.setAttribute('href', '#i-check');
			} catch (err) {
				// 瀏覽器不讓複製（例如不是 https）：帳號就在旁邊，自己看就好
			}
			setTimeout(() => icon.setAttribute('href', '#i-copy'), 1600);
		});
	}
});

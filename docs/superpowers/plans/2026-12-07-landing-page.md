# 首頁（民眾版／專業版）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal：** 沒登入的人打開 `/` 看到介紹頁（預設民眾版、可切到專業版），已登入的人打開 `/` 照舊進總覽或引導。

**Architecture：** 不新增 Controller，也不新增網址。`HomeController.home` 先看有沒有登入：沒登入回傳新的模板 `landing/index`，有登入走原本的流程。`SecurityConfig` 只把 `GET /` 開放給沒登入的人。頁面上的文字都寫死在模板裡，只有展示帳號的帳密從 `DemoAccount` 讀。切換版本、`#pro`、捲動出現、註冊說明、複製帳號都在瀏覽器裡做，用一支小的 `landing.js`。

**Tech Stack：** Java 21、Spring Boot 4.1.1、Spring Security、Thymeleaf、JUnit 5、MockMvc、Testcontainers MySQL 8.4；純 CSS／JS，不加套件。

**Spec：** `docs/spec.md` 第 3 節「首頁」1–8、4.10-2、7.3-5、DR-081；設計稿 `docs/overview/landing-styles.html` 的風格 A。

## Global Constraints

- Controller 不可直接呼叫 Repository；Controller 與模板不做計算（首頁本來就沒有計算）。
- 已登入的使用者打開 `/`，行為必須和現在完全一樣（引導轉址、總覽、`?month=`）。
- 除了 `GET /`，其他網址沒登入時照舊轉到 `/login`。
- 不加新套件、不加新的外部資源（現有的只有 theme-techo.css 載入的 Google 字型）。
- 文字照設計稿；設計稿裡的 `{{密碼}}` 換成 `DemoAccount` 的值，沒設定展示帳號時整塊不顯示。
- 每個 Task 做完先跑 `./mvnw -q test`；給使用者看過、同意後才 commit；不要 push。

## Review Focus

1. **已登入的人被當成訪客**：例如用「記住我」cookie 回來的人，打開 `/` 必須看到總覽，不是首頁 → Task 1 的 `rememberedUserSeesOverview`。
2. **開放 `/` 不小心開放了別的網址**：除了 `/` 以外（例如 `/stocks`、`/settings`），沒登入時照舊轉登入 → Task 1 的 `otherPagesStillNeedLogin`。
3. **本機誤顯示展示帳號**：沒設 `DEMO_USERNAME` 時，首頁不出現帳密區塊 → Task 1 的 `landingHidesDemoWhenOff`。
4. **展示帳號的密碼裡有 HTML 特殊字元**：要被跳脫，不能變成網頁的一部分 → Task 1 的 `demoPasswordIsEscaped`（用 `th:text`，不用 `th:utext`）。
5. **手機寬度**：390px 時導覽列換行、沒有橫向捲軸、「用展示帳號試用」在第一個畫面看得到 → Task 2 的手動檢查。

---

### Task 1：路由、安全設定與測試

**Files：**
- Modify：`src/main/java/com/sideproject/stockledger/config/SecurityConfig.java`（`requestMatchers(HttpMethod.GET, "/").permitAll()`，放在 `anyRequest().authenticated()` 前面）
- Modify：`src/main/java/com/sideproject/stockledger/controller/HomeController.java`
- Create：`src/main/resources/templates/landing/index.html`（這個 Task 先放最小內容：標題、兩個版本的區塊標記、展示帳號區塊、登入連結；Task 2 再補完整版面）
- Test：`src/test/java/com/sideproject/stockledger/controller/LandingPageTest.java`、`LandingDemoTest.java`

**Interfaces：**
- `HomeController.home(..., @AuthenticationPrincipal AppUserDetails user, ...)`：`user == null` → `demo.enabled()` 時放 `demoUsername`、`demoPassword`，回傳 `"landing/index"`；否則照原本流程。注入 `DemoAccount`。
- 模板裡用 `data-for="public"`／`data-for="pro"` 標記兩個版本的區塊；`<body data-view="public">`。

- [ ] **Step 1：寫失敗的測試 `LandingPageTest`**（不設 `app.demo.*`）
  - `anonymousSeesLanding`：沒登入 GET `/` → 200，view 是 `landing/index`，內容有「民眾版」「專業版」和連到 `/login` 的連結。
  - `landingHidesDemoWhenOff`：內容沒有「展示帳號」。
  - `otherPagesStillNeedLogin`：沒登入 GET `/stocks`、`/settings` → 轉到 `/login`。
  - `loggedInUserSeesOverview`：已完成引導的使用者 GET `/` → 內容有「淨資產」、沒有「專業版」。
  - `rememberedUserSeesOverview`：先登入拿到 remember-me cookie，用新的請求只帶 cookie GET `/` → 內容有「淨資產」。
- [ ] **Step 2：寫失敗的測試 `LandingDemoTest`**（`@TestPropertySource` 設 `app.demo.username=demo`、`app.demo.password=a<b&"c`）
  - `landingShowsDemo`：內容有「展示帳號」和 `demo`。
  - `demoPasswordIsEscaped`：內容有 `a&lt;b&amp;&quot;c`，沒有原始的 `a<b&"c`。
- [ ] **Step 3：執行，確認失敗**
  - Run：`./mvnw -q test -Dtest='Landing*Test'`
  - Expected：`anonymousSeesLanding`、`landingShowsDemo`、`demoPasswordIsEscaped` 失敗（現在沒登入會被轉到登入頁）；其他通過。
- [ ] **Step 4：照 Interfaces 實作**
- [ ] **Step 5：執行，確認全部通過**：`./mvnw -q test -Dtest='Landing*Test'`，再跑 `./mvnw -q test`
- [ ] **Step 6：給使用者看，同意後 commit**：`feat: 沒登入時 / 顯示首頁（DR-081）`

### Task 2：首頁版面、樣式與互動

**Files：**
- Modify：`src/main/resources/templates/landing/index.html`（照設計稿風格 A 補完所有段落與文字）
- Create：`src/main/resources/static/css/landing.css`（只放首頁用的版面；顏色、字型用 `app.css`／`theme-techo.css` 現有的變數）
- Create：`src/main/resources/static/js/landing.js`

**內容：**
- 照 spec 第 3 節「首頁」2、4、5 的段落順序；文字照設計稿（含使用者在留言改過的三處：拿掉手帳橫線、「股價來自證交所與櫃買中心」、「跌 30.3% 後開始追繳」）。
- 專業版數字：80 筆決策紀錄、84 個測試類別、16 個 migration。寫這個 Task 時重新數一次，用當時的數字（DR-081 寫明發版前人工更新）。
- `landing.js` 做五件事：版本切換（`aria-pressed`）、網址是 `#pro` 時打開專業版、捲動出現與標語逐詞亮起（`IntersectionObserver`，`prefers-reduced-motion` 時直接顯示）、註冊說明的彈出框（Esc 和點外面會關）、複製展示帳號。
- 不用 `localStorage`：重新整理回到預設的民眾版，只有 `#pro` 會打開專業版。

- [ ] **Step 1：補完模板、CSS、JS**
- [ ] **Step 2：執行 `./mvnw -q test`**，Expected：全部 PASS（Task 1 的測試仍通過）
- [ ] **Step 3：手動檢查**（本機啟動，沒登入打開 `http://localhost:8080/`）
  - 民眾版、專業版都能切換；`/#pro` 直接打開專業版。
  - 寬度 1280 與 390 都沒有橫向捲軸，390 時「用展示帳號試用」在第一個畫面。
  - 「註冊」跳出說明；登入後打開 `/` 是總覽。
  - 這一步要重啟本機的 app 容器，**先問使用者**。
- [ ] **Step 4：給使用者看，同意後 commit**：`feat: 首頁民眾版與專業版的版面（DR-081）`

### Task 3：規格

- [ ] **Step 1**：`docs/spec.md` 第 9 節把「實作首頁」打勾；如果實作時有和規格不同的地方，在第 3 節「首頁」補上。
- [ ] **Step 2：給使用者看，同意後 commit**：`docs: 首頁完成（DR-081）`

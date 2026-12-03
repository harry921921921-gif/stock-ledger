# 股票分割自動記錄 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 抓證交所／櫃買中心的分割與面額變更公告，使用者登入後打開總覽或股票頁時自動記分割，並在總覽與股票頁提醒。

**Architecture:** 排程（`MarketDataService`，平日 14:10、15:00 補抓）只抓公告存進共用表 `stock_split_announcement`。`AutoSplitService.applyPending()` 由 `HomeController GET /` 與 `StockController GET /stocks` 在組畫面前呼叫，用登入者身分逐筆公告呼叫既有的 `StockSplitService.record`（同一套 DR-058 規則），結果寫進 `auto_split_record`。提醒由 `NoticeService` 只讀 Repository 組出來（不依賴其他 Service，避免循環依賴）。

**Tech Stack:** Java 21、Spring Boot、Spring Data JPA、Flyway、MySQL 8.4、Thymeleaf、JUnit 5、Testcontainers（既有 `TestcontainersConfig`、`FakeTwseConfig`）。

**Spec:** `docs/spec.md` 4.2-8、4.2-9、6 節（StockSplitAnnouncement、AutoSplitRecord、SplitAlertDismissal）、7.1-7、DR-058、DR-072。

## Global Constraints

- 套件 `com.sideproject.stockledger`；Controller 不呼叫 Repository；Controller 與模板不做計算。
- 公式放純 Java Calculator（不依賴 Spring），每個都要 JUnit。
- 金額、比例、股價一律 `BigDecimal`，除法、`setScale` 都明確指定 `RoundingMode`；中間值 10 位 `HALF_UP`。
- Schema 只能新增 migration：這次是 `V16__auto_split.sql`；日期用 `DATE`／`DATETIME`，不用 `TIMESTAMP`；股價 `DECIMAL(12,4)`；每張表流水號主鍵、所有關聯建外鍵。
- 個人資料表有 `user_id`，每個 Repository 查詢都帶登入者 `user_id`（`CurrentUser.id()`）；排程不碰個人資料。
- 比例只用公告上的數字；唯一例外是 TWTCAU／etfSplitRslt 的「停止前收盤 ÷ 參考價」四捨五入成整數，和整數差超過 1% 就不自動記。
- 自動記只處理恢復買賣日 ≥ `AutoSplitService.SINCE = 2026-11-26` 的公告（spec 4.2-9「起點」）。
- 跌幅門檻 30% 不寫死在程式邏輯裡的魔術數字：放 `RateSetting` 的新種類 `SPLIT_ALERT_DROP`（法定、全域，生效日 2026-11-26，值 0.30）。
- 不加新套件；不 `git push`；commit 前給使用者看。

## Review Focus

1. **重新整理頁面、兩個分頁同時打開**：同一筆公告只能記一次（`auto_split_record` 的 `UNIQUE (user_id, announcement_id)`，撞到就當作別人已處理）→ Task 4 的 `applyTwiceRecordsOnce`。
2. **自動記被擔保規則擋下**：持股、擔保股數都不能被改到一半（`StockSplitService.record` 在自己的交易裡失敗就整個 rollback），結果記成「要使用者處理」並附原因 → Task 4 的 `blockedByCollateralLeavesNothingChanged`。
3. **同一筆分割在預告表和恢復買賣參考價表都有**：只存一筆，比例以預告表為準；只有參考價表才用算的比例 → Task 3 的 `previewRatioWinsOverComputed`。
4. **公告裡的代號不在股票清單**（例如還沒抓到的新 ETF）：略過那一筆，其他照存，不算抓取失敗 → Task 3 的 `unknownCodeSkipped`。
5. **跌幅提醒遇到連假**：比的是「前一個有收盤價的交易日」，不是日曆上的昨天 → Task 5 的 `dropComparesPreviousTradingDay`。

---

### Task 1: 資料表、Entity、Repository

**Files:**
- Create: `src/main/resources/db/migration/V16__auto_split.sql`
- Create: `src/main/java/com/sideproject/stockledger/entity/SplitKind.java`（`SPLIT`、`REVERSE_SPLIT`、`PAR_CHANGE`，各帶中文 `label()`：分割、反分割、面額變更）
- Create: `entity/StockSplitAnnouncement.java`、`entity/AutoSplitRecord.java`、`entity/AutoSplitOutcome.java`（`RECORDED`、`NOT_HELD`、`ALREADY_RECORDED`、`NEEDS_USER`）、`entity/SplitAlertDismissal.java`
- Create: `repository/StockSplitAnnouncementRepository.java`、`repository/AutoSplitRecordRepository.java`、`repository/SplitAlertDismissalRepository.java`
- Modify: `RateSetting` 的種類列舉加 `SPLIT_ALERT_DROP`（照既有種類的寫法）；V16 要 DROP 再重建 `rate_setting` 的種類 CHECK（照 V11 的寫法），並插入法定值（`user_id` NULL、全域、生效日 2026-11-26、0.30）
- Test: `src/test/java/com/sideproject/stockledger/repository/AutoSplitSchemaTest.java`

**Interfaces:**
- Produces:
  - 表 `stock_split_announcement`：`id`、`stock_id` FK→stock、`halt_date DATE NULL`、`resume_date DATE NOT NULL`、`kind VARCHAR(20)`（CHECK 三種）、`ratio DECIMAL(19,8) NOT NULL`、`ratio_from_prices BOOLEAN NOT NULL`（比例是不是用價格算的）、`source VARCHAR(20)`（`TWSE_ETF`、`TWSE_PAR`、`TPEX_ETF`）、`fetched_at DATETIME`；`UNIQUE (stock_id, resume_date)`。共用，沒有 `user_id`。
  - 表 `auto_split_record`：`id`、`user_id` FK→app_user、`announcement_id` FK、`outcome VARCHAR(20)` CHECK、`trade_id` FK→trade NULL、`message VARCHAR(200) NULL`、`created_at DATETIME`；`UNIQUE (user_id, announcement_id)`。
  - 表 `split_alert_dismissal`：`id`、`user_id` FK、`stock_id` FK、`trade_date DATE`；`UNIQUE (user_id, stock_id, trade_date)`。
  - `StockSplitAnnouncementRepository`：`Optional<StockSplitAnnouncement> findByStockIdAndResumeDate(Long stockId, LocalDate d)`、`List<StockSplitAnnouncement> findByResumeDateBetween(LocalDate from, LocalDate to)`、`List<StockSplitAnnouncement> findByStockIdAndResumeDateBetween(Long stockId, LocalDate from, LocalDate to)`
  - `AutoSplitRecordRepository`：`boolean existsByUserIdAndAnnouncementId(Long userId, Long announcementId)`、`List<AutoSplitRecord> findByUserIdAndCreatedAtAfter(Long userId, LocalDateTime after)`、`Set<Long> findTradeIdsByUserId(Long userId)`（`@Query`，只回 `trade_id` 不是 null 的）
  - `SplitAlertDismissalRepository`：`boolean existsByUserIdAndStockIdAndTradeDate(Long userId, Long stockId, LocalDate d)`
  - 三個 Entity 都用 static factory（照 `Trade.create` 的寫法），`AutoSplitRecord.of(Long userId, Long announcementId, AutoSplitOutcome outcome, Long tradeId, String message, LocalDateTime now)`

- [ ] **Step 1: 寫失敗的測試** `AutoSplitSchemaTest`（`@SpringBootTest`、`@ActiveProfiles("test")`、`@Import({TestcontainersConfig.class, FakeTwseConfig.class})`）
  - `announcementUniquePerStockAndResumeDate`：同一 stock 同一 resume_date 存第二筆 → `DataIntegrityViolationException`
  - `recordUniquePerUserAndAnnouncement`：同一 user、同一公告存第二筆 → `DataIntegrityViolationException`
  - `splitAlertDropRateSeeded`：`RateSetting` 查 `SPLIT_ALERT_DROP` 在 2026-11-26 的值 `compareTo(new BigDecimal("0.30")) == 0`
- [ ] **Step 2:** `mvnw -q test -Dtest=AutoSplitSchemaTest` → FAIL（表不存在）
- [ ] **Step 3:** 寫 V16 與 Entity／Repository。
- [ ] **Step 4:** 同一指令 → PASS；`mvnw -q test` 全部通過（Flyway 驗證既有 V1～V15 沒被改）。
- [ ] **Step 5: Commit** `feat: 分割公告與自動記錄的資料表（DR-072）`

---

### Task 2: 比例計算 Calculator

**Files:**
- Create: `src/main/java/com/sideproject/stockledger/calculator/SplitRatioCalculator.java`
- Test: `src/test/java/com/sideproject/stockledger/calculator/SplitRatioCalculatorTest.java`

**Interfaces:**
- Produces:
  - `static Optional<BigDecimal> fromPrices(BigDecimal closeBeforeHalt, BigDecimal referencePrice)`：比例 ＝ 前收盤 ÷ 參考價（10 位 `HALF_UP`）。比例 ≥ 1：四捨五入成整數 n，`|比例 − n| ÷ n ≤ 0.01` 回 `n`，否則 empty。比例 < 1（反分割）：算 1 ÷ 比例 的整數 m，同樣 1% 規則，回 `1/m`（10 位 `HALF_UP`）。參考價 ≤ 0 回 empty。
  - `static boolean isAutoRecordable(BigDecimal ratio)`：是整數（`stripTrailingZeros().scale() <= 0`）且 2 ≤ ratio ≤ 100。

- [ ] **Step 1: 寫失敗的測試**
  - `fromPrices(117.80, 23.56)` → `5`（00662 實際資料）
  - `fromPrices(443.15, 20.14)` → `22`（00631L，差 0.016%）
  - `fromPrices(306.00, 12.75)` → `24`（00685L）
  - `fromPrices(5.18, 25.90)` → `0.2`（00674R 反分割，`compareTo` 比）
  - `fromPrices(100, 37)` → empty（2.70 離 3 超過 1%）
  - `fromPrices(100, 0)` → empty
  - `isAutoRecordable(8.00000000)` true、`(2.5)` false、`(1)` false、`(101)` false、`(0.2)` false
- [ ] **Step 2:** `mvnw -q test -Dtest=SplitRatioCalculatorTest` → FAIL
- [ ] **Step 3:** 實作。
- [ ] **Step 4:** 同一指令 → PASS
- [ ] **Step 5: Commit** `feat: 分割比例計算（DR-072）`

---

### Task 3: 抓公告（Client、Parser、MarketDataService）

**Files:**
- Modify: `service/TwseClient.java`、`service/HttpTwseClient.java`、`service/TwseParser.java`、`service/MarketDataService.java`、`entity/PriceUpdateLog.java`
- Modify: `src/test/java/com/sideproject/stockledger/FakeTwseConfig.java`
- Test: `service/TwseParserTest.java`、`service/MarketDataServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 `StockSplitAnnouncement`／Repository；Task 2 的 `SplitRatioCalculator.fromPrices`
- Produces:
  - `TwseClient` 新增：`String twseEtfSplitNoticesJson()`（GET `/rwd/zh/split/TWTC9U?response=json`）、`String twseEtfSplitResultsJson(LocalDate from, LocalDate to)`（GET `/rwd/zh/split/TWTCAU?startDate=yyyyMMdd&endDate=yyyyMMdd&response=json`）、`String twseParChangeNoticesJson(LocalDate from, LocalDate to)`（GET `/rwd/zh/change/TWTB7U?...`）、`String tpexEtfSplitNoticesJson()`（POST `/www/zh-tw/bulletin/etfSplit`，form `response=json`）、`String tpexEtfSplitResultsJson(LocalDate from, LocalDate to)`（POST `/www/zh-tw/bulletin/etfSplitRslt`；日期參數名稱實作時用瀏覽器開發者工具確認，查不到就不帶日期、只取預設範圍）。證交所走 `siteClient`、櫃買走 `tpexSiteClient`。
  - `TwseParser` 新增 `record SplitNotice(String code, LocalDate haltDate, LocalDate resumeDate, SplitKind kind, BigDecimal ratio, boolean ratioFromPrices)` 與五個 `List<SplitNotice> parse…(String json)`；民國日期 `115/11/17` → `2026-11-17`（`basicDate` 旁邊加 `rocDate(String)`）；數字去掉千分位逗號。
    - TWTC9U：`data` 每列 `[停止買賣日期, 代號, 名稱, 分割或反分割, 恢復買賣日期, 比率, …]`；「反分割」→ `REVERSE_SPLIT`。比率照公告存（公告定義是「後單位數／前單位數」，反分割時 < 1）。
    - TWTCAU：`[恢復買賣日期, 代號, 名稱, 分割或反分割（可能是空字串）, 停止前收盤, 參考價, …]`；比例用 `fromPrices`，empty 就略過那列；種類照比例 ≥ 1 判斷，`ratioFromPrices = true`。
    - TWTB7U：`[停止買賣日期, 代號, 名稱, 恢復買賣日期, 換股率, 變更前面額, 變更後面額, …]` → `PAR_CHANGE`，比例＝換股率。
    - 櫃買 etfSplit：`tables[0].data` 每列 `[代號, 名稱, 停止買賣日期, ETF分割率, 前淨值, 後淨值, 恢復買賣日期, 參考價]`；etfSplitRslt：`[恢復買賣日期, 代號, 名稱, 前收盤, 參考價, …]`（同 TWTCAU 用算的）。欄位順序照 2026-11-25 實際回傳；`stat` 不是 OK／ok 丟 `IllegalArgumentException`。
  - `PriceUpdateLog.SPLITS = "SPLITS"`、`PriceUpdateLog.TPEX_SPLITS = "TPEX_SPLITS"`
  - `MarketDataService.int refreshSplits()`、`int refreshTpexSplits()`：抓預告表（證交所再加面額變更，範圍今天 −30 天～今天 +60 天）與參考價表（今天 −30 天～今天），合併後逐筆存；`scheduled()` 在股價之後呼叫兩個；`retryMissing()` 在 `lastNotOk` 時補；`onStartup` 不抓。
  - 合併規則：同一代號同一恢復買賣日，預告表（`ratioFromPrices = false`）優先；資料庫已經有 `ratioFromPrices = true` 的那筆、這次拿到預告表，就更新比例並改成 false；已經是 false 的不動。代號不在 `stock` 表就略過（log info）。

- [ ] **Step 1: 寫失敗的測試**（fixture 用 2026-11-25 實際回傳的格式，存在測試類別常數）
  - `TwseParserTest.parsesTwseEtfSplitNotices`：0053、停止 2026-12-02、恢復 2026-12-08、`SPLIT`、比例 `8`
  - `TwseParserTest.parsesTwseEtfSplitResultsWithComputedRatio`：00662 → 恢復 2026-11-17、比例 5、`ratioFromPrices` true；00674R → `REVERSE_SPLIT`、0.2；00631L 種類欄空字串 → `SPLIT`、22
  - `TwseParserTest.parsesParChange`：6949、恢復 2026-09-07、`PAR_CHANGE`、比例 20
  - `TwseParserTest.parsesTpexEtfSplitEmptyTable`：`data: []` → 空 list
  - `TwseParserTest.splitStatNotOkThrows`
  - `MarketDataServiceTest.previewRatioWinsOverComputed`：先只給參考價表（00662，算出 5）→ 存一筆 true；再給預告表同一天比例 5 → 還是一筆、`ratioFromPrices` false
  - `MarketDataServiceTest.unknownCodeSkipped`：預告表有 `9999` 不在股票清單 + 0053 在 → 只存 0053，log 結果是成功
  - `MarketDataServiceTest.splitFetchFailureLogged`：client 丟例外 → `SPLITS` 一筆失敗紀錄，股價照常寫入
- [ ] **Step 2:** `mvnw -q test -Dtest=TwseParserTest,MarketDataServiceTest` → FAIL
- [ ] **Step 3:** 實作；`FakeTwseConfig` 每個新方法預設回合法的空資料（證交所 `{"stat":"OK","data":[]}`、櫃買 `{"tables":[{"data":[]}],"stat":"ok"}`），加 `public String twseEtfSplitNotices` 等欄位讓測試覆寫。
- [ ] **Step 4:** 同一指令 → PASS；`mvnw -q test` 全部通過。
- [ ] **Step 5: Commit** `feat: 平日 14:10 抓證交所、櫃買中心的分割與面額變更公告（DR-072）`

---

### Task 4: 打開頁面時自動記分割

**Files:**
- Create: `service/AutoSplitService.java`
- Modify: `controller/HomeController.java`（`GET /` 先呼叫 `autoSplits.applyPending()` 再組畫面）、`controller/StockController.java`（`GET /stocks` 同樣）
- Test: `service/AutoSplitServiceTest.java`

**Interfaces:**
- Consumes: `StockSplitService.record(SplitForm)`（DR-058，不改它的規則）、`TradeService.heldOn` 不直接用（`record` 裡面已經查持股）、Task 1 的 Repository、Task 2 的 `isAutoRecordable`
- Produces: `public int applyPending()`（回自動記了幾筆）；`static final LocalDate SINCE = LocalDate.of(2026, 11, 26)`

處理順序（每筆公告各自一個交易，用 `TransactionTemplate`；一筆失敗不影響其他）：
1. 撈 `resumeDate` 在 `SINCE`～今天、這個使用者還沒有 `auto_split_record` 的公告。
2. 恢復買賣日前一天（含）持股 ≤ 0 → `NOT_HELD`。
3. 這檔在停止買賣日（沒有就用恢復買賣日 −7 天）～恢復買賣日 +7 天已經有沒作廢的分割交易 → `ALREADY_RECORDED`。
4. `!isAutoRecordable(ratio)` 或種類是 `REVERSE_SPLIT` → `NEEDS_USER`（用價格算的比例在 Task 3 已經過 1% 檢查，算得出來就能自動記），`message` 寫原因（例如「1 股變 2.5 股，系統只能記整數比例」「反分割系統還不支援」）。
5. 否則呼叫 `splits.record(new SplitForm(resumeDate, code, ratio.intValueExact()))`；成功 → `RECORDED` + `trade_id`；丟 `TradeValidationException` → 那個交易 rollback，另開交易寫 `NEEDS_USER` + 例外訊息。
6. 寫 `auto_split_record` 撞 `UNIQUE` → 吞掉（別的請求已處理）。

注意：`record` 用的是「那天（含）以前的持股」，日期傳恢復買賣日，和手動記分割一致（DR-058）。第 2 步也用同樣的「含當天」。

- [ ] **Step 1: 寫失敗的測試**（沿用 `StockSplitTest` 的登入與清表寫法；Clock 固定 2026-12-08 14:30 台北）
  - `recordsSplitOnResumeDate`：0053 期初 2026-11-01 1,000 股，公告恢復 2026-12-08 比例 8 → `applyPending()` 回 1；持股 8,000；平均成本 ÷ 8；`auto_split_record` 一筆 `RECORDED`、`trade_id` 指向那筆分割
  - `applyTwiceRecordsOnce`：連呼叫兩次 → 第二次回 0，分割交易只有一筆
  - `voidedAutoSplitNotRecordedAgain`：作廢那筆後再 `applyPending()` → 0，持股回到 1,000
  - `notHeldIsRememberedAndNotRetried`：沒有 0053 → `NOT_HELD`；之後補一筆 2026-11-01 期初 → 再呼叫不記
  - `manualSplitCountsAsAlreadyRecorded`：先用 `StockSplitService.record` 手動記 2026-12-08 比例 8 → `ALREADY_RECORDED`，分割只有一筆
  - `blockedByCollateralLeavesNothingChanged`：擔保股數設成已經是分割後的股數（乘 8 會超過持股）→ `NEEDS_USER`、message 是 `record` 的擋下訊息；持股與擔保股數都沒變、沒有分割交易
  - `nonIntegerRatioNeedsUser`：`PAR_CHANGE` 比例 2.5 → `NEEDS_USER`、沒有交易
  - `beforeSinceIgnored`：00662 恢復 2026-11-17（< SINCE）→ 不處理、沒有任何 `auto_split_record`
  - `otherUsersUnaffected`：另一個使用者也持有 0053，以 amy 身分呼叫 → 只有 amy 的被記
- [ ] **Step 2:** `mvnw -q test -Dtest=AutoSplitServiceTest` → FAIL
- [ ] **Step 3:** 實作 `AutoSplitService` 與兩個 Controller 的呼叫。
- [ ] **Step 4:** 同一指令 → PASS；`mvnw -q test` 全部通過。
- [ ] **Step 5: Commit** `feat: 登入後打開總覽或股票頁時自動記分割（DR-072）`

---

### Task 5: 提醒、「不是分割」、交易列表標「系統自動」

**Files:**
- Modify: `service/NoticeService.java`（`overviewNotices()` 與 `stockAndFundingNotices()` 都加分割提醒；仍只依賴 Repository、`Clock`、`CurrentUser`；門檻用 `RateSettingRepository` 加既有的 `EffectiveRateSelector` 依日期取，不呼叫 `RateSettingService`）
- Create: `calculator/PriceDropCalculator.java`（純 Java）＋ `calculator/PriceDropCalculatorTest.java`
- Modify: `controller/StockController.java`：`GET /stocks/split` 加 `@RequestParam(required = false) LocalDate date`（預填日期）；新增 `POST /stocks/split-alerts/dismiss`（參數 `code`、`date`，呼叫 `NoticeService` 旁的新方法 `SplitAlertService.dismiss(String code, LocalDate date)` → 寫 `split_alert_dismissal`，導回 `/`）
- Create: `service/SplitAlertService.java`（只有 `dismiss`，`@Transactional`）
- Modify: `service/TradeService.java` 的 `view()`：交易列表每列多一個 `boolean auto`（`AutoSplitRecordRepository.findTradeIdsByUserId`）；`templates/stocks/index.html` 類型欄在 `auto` 時顯示「分割（系統自動）」
- Modify: `templates/fragments/notices.html`：`PageNotice` 加第三個欄位 `String actionUrl`（可空；有值時在同一列右邊顯示一個 POST 按鈕「不是分割」）。既有呼叫改成 `new PageNotice(text, url, null)`。
- Test: `service/NoticeServiceTest.java`

**Interfaces:**
- Consumes: Task 1、Task 4 寫出的 `auto_split_record`；`RateSetting` 的 `SPLIT_ALERT_DROP`（照既有讀費率的方式依日期取）
- Produces:
  - `PriceDropCalculator.static boolean droppedAtLeast(BigDecimal previousClose, BigDecimal close, BigDecimal threshold)`：`(previous − close) ÷ previous ≥ threshold`（10 位 `HALF_UP`）；`static int dropPercent(BigDecimal previousClose, BigDecimal close)`：跌幅百分比四捨五入成整數（`HALF_UP`），給提醒文字用
  - 提醒文字（照抄）：
    - `RECORDED`：`系統已自動記錄：{代號} 一股拆{比例}股（{證交所|櫃買中心}公告，恢復買賣 {M/d}）`，連到 `/stocks#trade-{tradeId}`（交易列表那列要有 `id="trade-{id}"`，作廢按鈕在那列）
    - `NEEDS_USER`：`{代號} 在 {M/d} 有{種類}公告，系統沒有自動記：{message}`，連到 `/stocks/split?code={代號}&date={恢復買賣日}`
    - 跌幅：`{代號} {M/d} 收盤比前一個交易日跌 {N}%，可能是分割或除權息，請對照券商 App`，連到 `/stocks/split?code=…&date=…`，`actionUrl` = 「不是分割」
  - 顯示期間：`RECORDED`／`NEEDS_USER` 在恢復買賣日 +30 天內；跌幅提醒只看每檔持股的最新收盤日，條件是：跌幅 ≥ 門檻、那檔在最新收盤日 ±7 天沒有分割公告、沒有被 dismiss、那檔在前一個交易日～最新收盤日沒有分割交易。

- [ ] **Step 1: 寫失敗的測試**
  - `PriceDropCalculatorTest`：`droppedAtLeast(117.80, 23.56, 0.30)` true；`(100, 71, 0.30)` false；`(100, 70, 0.30)` true；`dropPercent(117.80, 23.56)` = 80
  - `NoticeServiceTest.autoRecordedNotice`：放一筆 `RECORDED`（恢復 2026-12-08）→ `overviewNotices()` 含 `系統已自動記錄：0053 一股拆8股（證交所公告，恢復買賣 12/8）`
  - `NoticeServiceTest.autoRecordedNoticeExpiresAfter30Days`：Clock 2027-01-08 → 沒有那則
  - `NoticeServiceTest.dropComparesPreviousTradingDay`：持有 00662，收盤價只有 2026-11-13（117.80）和 2026-11-17（23.56），中間沒有價格 → 有跌幅提醒「跌 80%」
  - `NoticeServiceTest.dropAlertHiddenWhenAnnouncementExists`：同上但有 00662 恢復 2026-11-17 的公告 → 沒有跌幅提醒
  - `NoticeServiceTest.dropAlertHiddenAfterDismiss`：`SplitAlertService.dismiss("00662", 2026-11-17)` 後 → 沒有
  - `NoticeServiceTest.dropAlertHiddenAfterManualSplit`：記了 2026-11-17 的分割 → 沒有
- [ ] **Step 2:** `mvnw -q test -Dtest=PriceDropCalculatorTest,NoticeServiceTest` → FAIL
- [ ] **Step 3:** 實作。
- [ ] **Step 4:** 同一指令 → PASS；`mvnw -q test` 全部通過。
- [ ] **Step 5: 在測試站實際看一次**：重建測試站 jar，Victor 登入；用 SQL 在測試資料庫放一筆 0053 恢復 2026-11-26 比例 8 的公告與 0053 期初持股（測試資料，用完作廢），打開總覽確認自動記錄與提醒文字；截圖給使用者看。
- [ ] **Step 6: Commit** `feat: 分割自動記錄的提醒、「不是分割」、交易列表標系統自動（DR-072）`

---

### Task 6: 文件

**Files:**
- Modify: `docs/superpowers/specs/2026-11-19-review-and-decisions.md` 進度紀錄加一列（commit、測試數）
- Modify: `CLAUDE.md` 外部資料那一行補「分割與面額變更公告（DR-072）」

- [ ] **Step 1:** 補文件；`mvnw -q test` 全部通過，記下測試數。
- [ ] **Step 2: Commit** `docs: 分割自動記錄進度（DR-072）`（commit 前先給使用者看）

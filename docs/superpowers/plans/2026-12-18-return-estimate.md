# 報酬計算機 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 新增試算頁「報酬計算機」：自己填年化報酬率推估持有 N 年的資產；也可以選一檔股票，帶入它成立以來含息、配息再投入的年化報酬率（用證交所、櫃買中心官方資料，算分割、面額變更、減資）。

**Architecture:** 官方的「前收盤、參考價」原始數字由新的 `PriceAdjustmentService` 在啟動時與平日排程背景抓進共用表 `price_adjustment_event`；`ReturnEstimateService` 找起點與終點收盤價、讀事件，交給純 Java 的 `ReturnEstimateCalculator` 算；Controller 與模板只顯示。

**Tech Stack:** Java 21、Spring Boot、Thymeleaf、MySQL 8.4、Flyway、JUnit 5、Testcontainers（現有）。不加任何新套件。

**Spec:** `docs/spec.md` 3（5b）、5.7、6、7.1-2、7.1-8、DR-101、DR-102；查證 `docs/superpowers/specs/2026-12-18-return-estimate-data-research.md`；示意稿 `docs/superpowers/mockups/return-estimate.html`。

## Global Constraints

- 套件 `com.sideproject.stockledger`；Controller 不碰 Repository；Controller 與模板不計算。
- 金額、股價、報酬率一律 `BigDecimal`；中間值 `MathContext` 至少 10 位、`HALF_UP`；報酬率 ×100 後 `HALF_UP` 到小數 2 位；金額 `HALF_UP` 到元。
- 次方一律 exp(y × ln x)，用 `BigDecimalMath`（Task 1）。
- 新 migration 只有 `V24__price_adjustment.sql`；日期用 `DATE`／`DATETIME`；股價 `DECIMAL(12,4)`；有外鍵。
- 共用資料（沒有 `user_id`）：`price_adjustment_event`、`price_adjustment_fetch`、`stock.first_trade_date`。頁面不讀任何使用者資料，但要登入。
- 官方資料只由程式抓；每次請求間隔 `app.market.request-pause`（正式 5 秒，測試 0）；`app.market.enabled=false` 時啟動與排程都不抓。
- 網路請求不放在資料庫交易裡（同 `DividendScheduleService`）。
- 資料起點（spec 5.7-2）：ETF（含債券 ETF）上市 `2003-05-05`、上櫃 `2008-01-01`；一般股票上市 `2011-01-01`、上櫃 `2013-01-01`。
- 固定文字（spec 5.7-7）：「過去績效不代表未來。以上只用歷史報酬推估，不含手續費、稅與二代健保。」；上櫃加註「櫃買中心的面額變更與 ETF 反分割歷史資料沒有納入」。
- 計算機輸入（spec 5.7）：年化報酬率 −99.99～100；持有年數 1～50（預設 20）；單筆、每月定期定額各 0～1,000,000,000,000 元，至少一個大於 0；定期定額月初投入。
- 每個 Task 做完：`./mvnw test` 全過 → 給使用者看 diff → 使用者執行確認 → 同意才 commit；不 push；新 migration 不套用到使用者 8080 的 Docker 資料庫（驗收用 8081 預覽或測試容器）。

## Review Focus

1. **股票中間停牌好幾個月**（二分法找第一個有成交的月份會跳過）：找到的月份往前一個月一定要沒資料才算數；測試 `firstTradeMonth_skipsSuspension` 放在 Task 6。
2. **同一天兩種事件**（例如同日除息又恢復買賣）：唯一鍵含 `kind`，兩筆都要乘進去；測試 `sameDayTwoKinds_bothApplied` 放在 Task 2。
3. **官方欄位是「--」或 0**（例如沒有參考價的減資列）：那一列略過、不當成 1；測試 `parse_skipsDashAndZero` 放在 Task 4。
4. **終點收盤日早於起點**（剛上市、還沒有最新收盤價）：顯示「算不出來」，不丟例外；測試 `estimate_noLatestPrice` 放在 Task 7。
5. **歷史資料準備到一半就關機**：下次啟動只補沒完成的年份，不從頭再抓；測試 `backfill_resumesMissingYearsOnly` 放在 Task 5。

已知限制（不寫測試，交給使用者知道）：一檔股票**第一次**按「帶入」時，如果它在資料起點以後才上市，要用二分法查個股日成交資訊找第一個交易日，每次請求間隔 5 秒，最久約 40 秒；找到後存進 `stock.first_trade_date`，之後就是馬上算好。停牌超過 6 個月的股票，起點可能抓到復牌那個月。

---

### Task 1: 把 ln、exp 搬到 `BigDecimalMath`

**Files:**
- Create: `src/main/java/com/sideproject/stockledger/calculator/BigDecimalMath.java`
- Modify: `src/main/java/com/sideproject/stockledger/calculator/XirrCalculator.java`（刪掉 `ln`、`lnNear1`、`exp` 與只給它們用的常數，改呼叫 `BigDecimalMath`）
- Test: `src/test/java/com/sideproject/stockledger/calculator/BigDecimalMathTest.java`

**Interfaces:**
- Produces: `public final class BigDecimalMath`，`public static final MathContext MC`（34 位、`HALF_UP`），`public static BigDecimal ln(BigDecimal x)`、`public static BigDecimal exp(BigDecimal y)`、`public static BigDecimal pow(BigDecimal base, BigDecimal exponent)`（＝ exp(exponent × ln base)，base > 0）。

- [ ] **Step 1：寫失敗的測試** `BigDecimalMathTest`：`ln(e)` 與 1 相差 < 1E-25；`exp(ln(6.798))` 與 6.798 相差 < 1E-25；`pow(1.1, 20)` 到小數 10 位 `HALF_UP` ＝ `6.7274999493`；`pow(1.25, 0.5)` 到 6 位 ＝ `1.118034`；`ln(0)` 丟 `IllegalArgumentException`。
- [ ] **Step 2：** `./mvnw test -Dtest=BigDecimalMathTest`，預期 FAIL（找不到類別）。
- [ ] **Step 3：** 把 `XirrCalculator` 的 `ln`／`lnNear1`／`exp` 原封搬到 `BigDecimalMath`，加 `pow`；`XirrCalculator` 改用它。`XirrCalculatorTest` 不改。
- [ ] **Step 4：** `./mvnw test -Dtest=BigDecimalMathTest,XirrCalculatorTest`，預期全過；再 `./mvnw test` 全過。
- [ ] **Step 5：** 給使用者看 diff，同意後 commit：`refactor: ln、exp 搬到 BigDecimalMath 共用（DR-101）`

### Task 2: `ReturnEstimateCalculator`（純 Java）

**Files:**
- Create: `calculator/PriceAdjustment.java`、`calculator/HistoricalReturn.java`、`calculator/Projection.java`、`calculator/ReturnEstimateCalculator.java`
- Test: `src/test/java/com/sideproject/stockledger/calculator/ReturnEstimateCalculatorTest.java`

**Interfaces:**
- Consumes: `BigDecimalMath.pow`、`BigDecimalMath.MC`。
- Produces:
  - `record PriceAdjustment(LocalDate date, BigDecimal preClose, BigDecimal refPrice)`
  - `record HistoricalReturn(LocalDate start, LocalDate end, long days, BigDecimal multiple, BigDecimal annualizedPercent, BigDecimal periodPercent)`：`multiple` 到 4 位；`annualizedPercent` 不滿 365 天是 `null`；`periodPercent` ＝ (multiple − 1) × 100，2 位。
  - `record Projection(BigDecimal invested, BigDecimal value, BigDecimal gain, BigDecimal totalReturnPercent)`：金額到元，報酬率 2 位。
  - `static HistoricalReturn historical(LocalDate start, BigDecimal startClose, LocalDate end, BigDecimal endClose, List<PriceAdjustment> events)`：只乘 `start < date ≤ end` 的事件（spec 5.7 公式）；`end` 不晚於 `start` 或任一價格不是正數丟 `IllegalArgumentException`。
  - `static Projection project(BigDecimal annualPercent, int years, BigDecimal lump, BigDecimal monthly)`：spec 5.7 公式，月初投入；`annualPercent` 為 0 時 FV₂ ＝ C × 12n。

- [ ] **Step 1：寫失敗的測試**（值都是手算可驗的）：
  - `historical_splitAndDividend`：2024-01-01 收 100、2026-01-01 收 30（731 天），事件 (2024-06-01, 50, 48)、(2025-06-18, 120, 30) → `multiple` ＝ `1.2500`、`annualizedPercent` ＝ `11.79`（1.25^(365/731) − 1）。
  - `historical_ignoresEventOnStartDay`：事件日期 ＝ start 不乘。
  - `sameDayTwoKinds_bothApplied`：同一天兩筆 (10, 5)、(10, 5) → 倍數 ×4。
  - `historical_underOneYear`：2026-05-20 收 10.00 → 2026-12-18 收 10.52、沒有事件 → `annualizedPercent` 為 null、`periodPercent` ＝ `5.20`、`days` ＝ 212。
  - `project_lumpOnly`：10%、20 年、單筆 100,000 → `value` ＝ `672750`、`invested` ＝ `100000`、`gain` ＝ `572750`、`totalReturnPercent` ＝ `572.75`。
  - `project_monthlyOnePercent`：`12.682503013197`%、1 年、每月 1,000 → `value` ＝ `12809`、`invested` ＝ `12000`。
  - `project_zeroRate`：0%、2 年、每月 1,000 → `value` ＝ `24000`、`gain` ＝ `0`、`totalReturnPercent` ＝ `0.00`。
  - `project_negativeRate`：−50%、1 年、單筆 1,000 → `value` ＝ `500`、`gain` ＝ `-500`。
- [ ] **Step 2：** `./mvnw test -Dtest=ReturnEstimateCalculatorTest`，預期 FAIL。
- [ ] **Step 3：** 實作上面的介面。年數 ＝ days ÷ 365（`MC`）；annualized ＝ `pow(multiple, 1 ÷ 年數)` − 1。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：** 給使用者看 diff，同意後 commit：`feat: 報酬計算機的公式 ReturnEstimateCalculator（DR-101、DR-102）`

### Task 3: V24 資料表、Entity、Repository

**Files:**
- Create: `src/main/resources/db/migration/V24__price_adjustment.sql`
- Create: `entity/AdjustmentKind.java`、`entity/AdjustmentSource.java`、`entity/PriceAdjustmentEvent.java`、`entity/PriceAdjustmentFetch.java`
- Create: `repository/PriceAdjustmentEventRepository.java`、`repository/PriceAdjustmentFetchRepository.java`
- Modify: `entity/Stock.java`（加 `firstTradeDate`）
- Test: `src/test/java/com/sideproject/stockledger/repository/PriceAdjustmentRepositoryTest.java`

**Interfaces:**
- Produces:
  - `enum AdjustmentKind { EX_RIGHT, SPLIT, REVERSE_SPLIT, PAR_CHANGE, REDUCTION }`
  - `enum AdjustmentSource { TWSE_EX_RIGHT, TWSE_ETF_SPLIT, TWSE_PAR, TWSE_REDUCTION, TPEX_EX_RIGHT, TPEX_ETF_SPLIT, TPEX_REDUCTION }`，每個有 `LocalDate firstDate()`（官方表最早查得到的日子：TWSE_EX_RIGHT `2003-05-05`、TWSE_ETF_SPLIT `2003-01-01`、TWSE_PAR `2003-01-01`、TWSE_REDUCTION `2011-01-01`、TPEX_EX_RIGHT `2007-01-01`、TPEX_ETF_SPLIT `2007-01-01`、TPEX_REDUCTION `2013-01-01`）與 `boolean yearly()`（只有兩個 EX_RIGHT 是 true）。
  - `PriceAdjustmentEvent.of(Long stockId, LocalDate eventDate, AdjustmentKind kind, BigDecimal preClose, BigDecimal refPrice, AdjustmentSource source, LocalDateTime fetchedAt)`
  - `PriceAdjustmentFetch.of(AdjustmentSource source, int year, LocalDate fetchedThrough)`，`setFetchedThrough(LocalDate)`
  - `PriceAdjustmentEventRepository`：`List<PriceAdjustmentEvent> findByStockIdAndEventDateAfterAndEventDateLessThanEqualOrderByEventDate(Long stockId, LocalDate after, LocalDate through)`、`boolean existsByStockIdAndEventDateAndKind(Long stockId, LocalDate date, AdjustmentKind kind)`
  - `PriceAdjustmentFetchRepository`：`Optional<PriceAdjustmentFetch> findBySourceAndYear(AdjustmentSource source, int year)`、`List<PriceAdjustmentFetch> findBySource(AdjustmentSource source)`
  - `Stock#getFirstTradeDate()`／`setFirstTradeDate(LocalDate)`

- [ ] **Step 1：寫 V24**：
  - `price_adjustment_event`：`id`、`stock_id BIGINT NOT NULL` FK → `stock(id)`、`event_date DATE NOT NULL`、`kind VARCHAR(20) NOT NULL`、`pre_close DECIMAL(12,4) NOT NULL`、`ref_price DECIMAL(12,4) NOT NULL`、`source VARCHAR(20) NOT NULL`、`fetched_at DATETIME NOT NULL`；`UNIQUE (stock_id, event_date, kind)`；`CHECK (pre_close > 0 AND ref_price > 0)`；kind、source 各一個 `CHECK ... IN (...)`，值照上面兩個 enum。
  - `price_adjustment_fetch`：`id`、`source VARCHAR(20) NOT NULL`、`year INT NOT NULL`、`fetched_through DATE NOT NULL`、`UNIQUE (source, year)`。
  - `ALTER TABLE stock ADD COLUMN first_trade_date DATE NULL`（共用：成立後第一個有成交的日子，由個股日成交資訊找到後存）。
- [ ] **Step 2：寫失敗的測試** `PriceAdjustmentRepositoryTest`（`@DataJpaTest` ＋ Testcontainers，照 `AppUserRepositoryTest` 的寫法）：存三筆事件（S−1 天、S＋10 天、E＋1 天），`findBy...After(S)...LessThanEqual(E)` 只回中間那筆；同 (stock, date, kind) 存第二筆丟 `DataIntegrityViolationException`；同 (stock, date) 不同 kind 可以存。
- [ ] **Step 3：** `./mvnw test -Dtest=PriceAdjustmentRepositoryTest`，預期 FAIL。
- [ ] **Step 4：** 實作 enum、Entity（`@Enumerated(STRING)`）、Repository。
- [ ] **Step 5：** 測試全過；`./mvnw test` 全過（Flyway 在測試容器跑 V24）。
- [ ] **Step 6：** 給使用者看 diff，同意後 commit：`feat: 價格調整事件共用表（V24，DR-101）`

### Task 4: 抓官方表與解析

**Files:**
- Modify: `service/TwseClient.java`、`service/HttpTwseClient.java`、`src/test/java/com/sideproject/stockledger/FakeTwseConfig.java`
- Create: `service/PriceAdjustmentParser.java`
- Test: `src/test/java/com/sideproject/stockledger/service/PriceAdjustmentParserTest.java`

**Interfaces:**
- Consumes: 現有 `twseDividendHistoryJson`、`tpexDividendHistoryJson`、`twseEtfSplitResultsJson`、`tpexEtfSplitResultsJson`；`TwseParser.anyDate`、`TwseParser.number`。
- Produces:
  - `TwseClient` 新方法：`String twseParChangeResultsJson(LocalDate from, LocalDate to)`（GET `/rwd/zh/change/TWTB8U?startDate=&endDate=&response=json`）、`String twseReductionResultsJson(LocalDate from, LocalDate to)`（GET `/rwd/zh/reducation/TWTAUU?...`）、`String tpexReductionResultsJson(LocalDate from, LocalDate to)`（POST `/www/zh-tw/bulletin/revivt`，body `startDate=yyyy/MM/dd&endDate=yyyy/MM/dd&response=json`）。
  - `HttpTwseClient` 讀取逾時從 30 秒改 60 秒（spec 7.1-8）。
  - `record PriceAdjustmentParser.Row(String code, LocalDate date, AdjustmentKind kind, BigDecimal preClose, BigDecimal refPrice)`
  - `static List<Row> parse(AdjustmentSource source, String json)`，照 source 選表頭（欄位照名稱找，找不到丟 `IllegalArgumentException`；證交所 `stat` 不是 `OK`、櫃買沒有 `tables` 也丟）：

    | source | 日期 | 代號 | 前收盤 | 參考價 | kind |
    | --- | --- | --- | --- | --- | --- |
    | TWSE_EX_RIGHT | 資料日期 | 股票代號 | 除權息前收盤價 | 除權息參考價 | EX_RIGHT |
    | TPEX_EX_RIGHT | 除權息日期 | 代號 | 除權息前收盤價 | 除權息參考價 | EX_RIGHT |
    | TWSE_ETF_SPLIT | 恢復買賣日期 | ETF代號 | 停止買賣前收盤價格 | 恢復買賣參考價 | 「分割(反分割)」欄是「反分割」→ REVERSE_SPLIT，否則 SPLIT |
    | TPEX_ETF_SPLIT | 恢復買賣日期 | 證券代號 | 最後交易日之收盤價格 | 恢復買賣開始參考價 | 前收盤 > 參考價 → SPLIT，否則 REVERSE_SPLIT |
    | TWSE_PAR | 恢復買賣日期 | 股票代號 | 停止買賣前收盤價格 | 恢復買賣參考價 | PAR_CHANGE |
    | TWSE_REDUCTION | 恢復買賣日期 | 股票代號 | 停止買賣前收盤價格 | 恢復買賣參考價 | REDUCTION |
    | TPEX_REDUCTION | 恢復買賣日期 | 股票代號 | 最後交易日之收盤價格 | 減資恢復買賣開始日參考價格 | REDUCTION |

    代號 `strip()`；前收盤或參考價是 null（「--」）或 ≤ 0 的列略過。

- [ ] **Step 1：寫失敗的測試** `PriceAdjustmentParserTest`，fixture 用查證時的真實回應節錄（研究文件）：
  - `twseExRight_2005Fields` 與 `twseExRight_2015Fields`：兩種表頭都讀得到；`94年01月11日` → 2005-01-11，前收盤 33.00、參考價 27.48。
  - `twseEtfSplit_0050`：`114/06/18`、`0050`、分割、188.65、47.16 → SPLIT，2025-06-18。
  - `tpexReduction_compactDate`：`1050108`、`3623`、43.80、66.00 → REDUCTION，2016-01-08。
  - `tpexExRight_rows`、`twseReduction_row`、`twsePar_row`、`tpexEtfSplit_reverse`（前收盤 3.28、參考價 22.96 → REVERSE_SPLIT）。
  - `parse_skipsDashAndZero`：參考價「--」或「0.00」的列不在結果裡。
  - `parse_wrongStatThrows`：`{"stat":"查詢開始日期小於100年1月1日，請重新查詢!"}` 丟 `IllegalArgumentException`。
- [ ] **Step 2：** `./mvnw test -Dtest=PriceAdjustmentParserTest`，預期 FAIL。
- [ ] **Step 3：** 實作 Parser、三個新 client 方法與 Fake（Fake 加 `twseParResults`、`twseReductionResults`、`tpexReductionResults` 欄位，預設空表）。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：** 給使用者看 diff，同意後 commit：`feat: 解析除權息、分割、面額變更、減資的官方參考價表（DR-101）`

### Task 5: `PriceAdjustmentService`：啟動與排程背景準備

**Files:**
- Create: `service/PriceAdjustmentService.java`、`dto/AdjustmentProgress.java`
- Modify: `entity/PriceUpdateLog.java`（不加常數，kind 用 `"ADJ_" + source.name()`，最長 18 字，欄位是 VARCHAR(20)）
- Test: `src/test/java/com/sideproject/stockledger/service/PriceAdjustmentServiceTest.java`

**Interfaces:**
- Consumes: Task 3 的 Repository、Task 4 的 client 與 `PriceAdjustmentParser.parse`、`StockRepository`、`PriceUpdateLogRepository`、`Clock`。
- Produces:
  - `record AdjustmentProgress(boolean ready, boolean running, int doneYears, int totalYears)`：只算兩個 yearly 來源的年份數。
  - `PriceAdjustmentService#refresh()`：每個來源補到今天，回傳寫入筆數（int）。yearly 來源：從 `firstDate()` 那年到今年，每一年一次請求，已經有 `fetched_through` ＝ 那年 12/31 的跳過；今年從 `fetched_through − 40 天`（沒抓過就 1/1）抓到今天。其他來源：沒抓過就從 `firstDate()` 一次抓到今天，之後從 `fetched_through − 40 天` 抓到今天；`price_adjustment_fetch` 用 year ＝ 今年記。每次請求之間 `sleep(pause)`。一個來源（或一年）失敗寫一筆失敗 PriceUpdateLog、繼續下一個。只存股票清單裡有的代號，已存在 (stock, date, kind) 的不重存。網路請求不在交易裡，寫入用 `TransactionTemplate`。
  - `progress()`：`ready` ＝ 每個來源都抓到今天以前最近的平日（不認得國定假日，所以用「fetched_through ≥ 今天 − 7 天」判斷）。
  - `@EventListener(ApplicationReadyEvent.class) onStartup()`：`enabled` 而且 `!progress().ready()` 時，用 virtual thread `price-adjustment-backfill` 跑 `refresh()`。
  - `@Scheduled(cron = "0 30 14 * * MON-FRI", zone = "Asia/Taipei") scheduled()`：`enabled` 時跑 `refresh()`（14:10 收盤價、14:20 配息之後）。
  - 同一時間只跑一個：`AtomicBoolean running`，已經在跑就直接回 0；`progress().running()` 讀它。

- [ ] **Step 1：寫失敗的測試** `PriceAdjustmentServiceTest`（`@SpringBootTest` ＋ `TestcontainersConfig` ＋ `FakeTwseConfig`，`Clock` 固定 2026-12-18；股票清單先放 0050、3623）：
  - `refresh_savesEventsForListedStocksOnly`：Fake 回 0050 與 9999 的列，只存 0050。
  - `refresh_twiceDoesNotDuplicate`：跑兩次，筆數不變。
  - `backfill_resumesMissingYearsOnly`：先放 TWSE_EX_RIGHT 2003～2020 年的 fetch 紀錄（12/31），再 `refresh()`，Fake 記錄的請求年份只有 2021～2026。
  - `refresh_oneSourceFails_othersContinue`：TWSE_REDUCTION 丟例外，其他來源照存，PriceUpdateLog 有一筆 `ADJ_TWSE_REDUCTION` 失敗。
  - `progress_readyAfterRefresh`：`refresh()` 前 `ready` 是 false、`totalYears` ＝ (2026−2003+1)＋(2026−2007+1) ＝ 44；之後 `ready` 是 true、`doneYears` ＝ 44。
- [ ] **Step 2：** `./mvnw test -Dtest=PriceAdjustmentServiceTest`，預期 FAIL。
- [ ] **Step 3：** 實作。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：真的抓一次（請使用者看）：** 在 8081 預覽（`stockledger-preview-db`，不是使用者的 8080）啟動，等背景跑完（log 出現 `price-adjustment-backfill` 完成，約 7 分鐘），查 `SELECT pre_close, ref_price FROM price_adjustment_event e JOIN stock s ON s.id = e.stock_id WHERE s.code = '0050' AND e.event_date = '2025-06-18'` → `188.6500`、`47.1600`；PriceUpdateLog 沒有 `ADJ_` 失敗紀錄。
- [ ] **Step 6：** 給使用者看 diff，同意後 commit：`feat: 啟動與平日 14:30 背景準備價格調整事件（DR-102）`

### Task 6: 找成立後第一個交易日

**Files:**
- Modify: `service/MarketDataService.java`
- Test: `src/test/java/com/sideproject/stockledger/service/MarketDataServiceTest.java`（加測試）

**Interfaces:**
- Consumes: 現有 `TwseParser.parseMonthlyQuotes`／`parseTpexMonthlyQuotes`、`StockPrice.of`、`newTransaction`。
- Produces:
  - `List<TwseParser.DailyQuote> monthCloses(String stockCode, YearMonth month)`：抓那個月（上市 STOCK_DAY、上櫃 tradingStock）、存進 `stock_price`（已有的不覆蓋，同 `closeOn`），回傳收盤價 > 0 的列、日期由小到大；抓不到丟 `MarketDataUnavailableException`（新的 `RuntimeException`，`service` 套件）。
  - `Optional<TwseParser.DailyQuote> firstCloseOnOrAfter(String stockCode, LocalDate floor)`：
    1. `stock.first_trade_date` 有值而且 ≥ floor → 回那天的收盤（`closeOn`）。
    2. floor 那個月有資料 → 回那個月 ≥ floor 的第一天（floor 以前就上市，不寫 `first_trade_date`）。
    3. 否則在 floor 月份～這個月之間二分法找「有資料、而且前一個月沒資料」的候選月份；再往前最多查 6 個月（停牌通常不超過這麼久），其中有資料就在 floor～那個月之間重找一次。回最後找到那個月的第一天，並把日期存進 `stock.first_trade_date`。
    4. 整段都沒資料 → `Optional.empty()`。每次請求之間 `sleep(pause)`。

- [ ] **Step 1：寫失敗的測試**（Fake 依月份回 JSON）：
  - `firstClose_listedBeforeFloor`：floor 2011-01-01，2011-01 有 01-03 收 100 → 回 2011-01-03、`first_trade_date` 仍是 null、只請求 1 次。
  - `firstClose_listedAfterFloor`：2023-07 起才有資料 → 回 2023-07 第一天，`first_trade_date` 存好；再查一次不再請求。
  - `firstTradeMonth_skipsSuspension`：2020-03 有、2020-04～06 沒有（停牌）、2020-07 以後有，floor 2019-01（沒資料）→ 回 2020-03 的第一天，不是 2020-07。（二分法找到候選後，往前一個個月確認前一個月沒資料，直到真的沒有為止。）
  - `firstClose_noDataAtAll` → `Optional.empty()`。
- [ ] **Step 2：** 預期 FAIL。
- [ ] **Step 3：** 實作。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：** 給使用者看 diff，同意後 commit：`feat: 找股票成立後第一個交易日（DR-102）`

### Task 7: `ReturnEstimateService`

**Files:**
- Create: `service/ReturnEstimateService.java`、`dto/StockReturnView.java`、`dto/ProjectionForm.java`、`dto/ReturnEstimateView.java`
- Test: `src/test/java/com/sideproject/stockledger/service/ReturnEstimateServiceTest.java`

**Interfaces:**
- Consumes: Task 2 Calculator、Task 3 Repository、Task 5 `progress()`、Task 6 `firstCloseOnOrAfter`、`StockPriceRepository`（最新一筆收盤）、`StockRepository`。
- Produces:
  - `record StockReturnView(String code, String name, String kindLabel, String marketLabel, LocalDate start, LocalDate end, String periodText, HistoricalReturn result, String note, boolean tpex, String problem)`：`periodText` 例「23 年 5 個月」；`note` 是起點說明，沒有就 null（例「1994 年以前上市；官方資料最早只到 2011 年，所以從 2011-01-03 起算」寫法見 spec 5.7-2；第一個交易日就是資料起點那個月時寫「YYYY 年以前上市」）；`problem` 不是 null 時其他數字都不顯示。
  - `record ProjectionForm(String stockCode, BigDecimal ratePercent, Integer years, BigDecimal lump, BigDecimal monthly)`（`@Valid` 註解照 Global Constraints 的範圍；lump、monthly 至少一個 > 0 用 `@AssertTrue`）。
  - `record ReturnEstimateView(AdjustmentProgress progress, StockReturnView stock, BigDecimal suggestedRate, Projection projection, List<StockOption> stocks)`；`record StockOption(String code, String name)`（全部股票清單，給 datalist）。
  - `ReturnEstimateService#stockReturn(String code)`：起點 floor（Global Constraints）、`firstCloseOnOrAfter`、最新收盤、事件 → `historical`；`suggestedRate` ＝ `annualizedPercent`（不滿一年是 null）。
  - `ReturnEstimateService#view(ProjectionForm form)`：組 `ReturnEstimateView`；`form` 有 rate 就 `project(...)`。
  - `problem` 文字：沒有這檔股票「股票清單裡沒有 XXXX」；`!progress.ready()`「歷史資料還在準備，完成前不能從股票帶入」；查不到收盤價「查不到收盤價，算不出來」；抓個股日成交資訊失敗「暫時抓不到證交所／櫃買中心的資料，請稍後再試」。

- [ ] **Step 1：寫失敗的測試**（Testcontainers；直接寫 `stock_price`、`price_adjustment_event`、`price_adjustment_fetch` 讓 `ready` 為 true；Fake 月份資料）：
  - `estimate_etfFromListing`：ETF 上市、first trade 2023-07-12 收 15.00、最新 2026-12-18 收 21.30、事件一筆 → `start` 2023-07-12、`note` null、`suggestedRate` 等於 Calculator 對同樣輸入算出的值。
  - `estimate_oldStockFromFloor`：一般股票、2011-01 就有資料 → `start` 是 2011-01 第一個交易日、`note` 含「官方資料最早只到 2011 年」。
  - `estimate_tpexFlag`：上櫃 → `tpex` true。
  - `estimate_underOneYear`：`suggestedRate` null。
  - `estimate_notReady`：fetch 紀錄不完整 → `problem` ＝「歷史資料還在準備，完成前不能從股票帶入」。
  - `estimate_noLatestPrice`：沒有任何收盤價 → `problem` ＝「查不到收盤價，算不出來」，不丟例外。
- [ ] **Step 2：** 預期 FAIL。
- [ ] **Step 3：** 實作。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：** 給使用者看 diff，同意後 commit：`feat: 報酬計算機的 Service（DR-102）`

### Task 8: 試算頁（Controller、模板、選單）

**Files:**
- Create: `controller/ReturnEstimateController.java`、`templates/tools/return-estimate.html`
- Modify: `templates/fragments/layout.html`（「現金流」後面加「試算」，手機收進「更多」）、`static/css/app.css`（示意稿的 `.est-picker`、`.est-facts`、`.disclaimer`、`.est-form-grid`）
- Test: `src/test/java/com/sideproject/stockledger/controller/ReturnEstimateControllerTest.java`

**Interfaces:**
- Consumes: Task 7 `ReturnEstimateService#view`。
- Produces: `GET /tools/return-estimate`（參數 `stockCode`、`ratePercent`、`years`、`lump`、`monthly`，都選填；按「帶入」只送 `stockCode`，回來時年化報酬率欄位填 `suggestedRate`）；`model` 屬性 `view`、`form`、`active="tools"`。用 GET：不改任何資料，網址可以存成書籤。

- [ ] **Step 1：寫失敗的測試**（`@SpringBootTest` ＋ MockMvc，照 `CashFlowControllerTest`）：
  - 沒登入 → 導到登入頁。
  - 登入、沒參數 → 200，頁面有「試算 · 報酬計算機」、持有年數預設 `20`、有 spec 5.7-7 的固定文字。
  - `ratePercent=10&years=20&lump=100000` → 頁面有 `672,750`。
  - `years=51` → 欄位錯誤訊息，不算結果。
  - `lump=0&monthly=0&ratePercent=8` → 「單筆和定期定額至少填一個」。
  - 帶入上櫃股票 → 頁面有「櫃買中心的面額變更與 ETF 反分割歷史資料沒有納入」。
- [ ] **Step 2：** 預期 FAIL。
- [ ] **Step 3（版面）：** 一律用專案現有版面「手帳・薄荷」（DR-076）：頁面結構照 `cashflow/index.html`（`fragments/layout :: sidebar`、`page-header`、`stat-grid`／`stat-card` 等既有 class），載入 `app.css`（它會 @import `theme-techo.css`）；新加的 `.est-*`、`.disclaimer` 只用 CSS 變數（`--surface`、`--line`、`--warn-bg` …），不寫死顏色與字型，薄荷主題才蓋得過去。示意稿是用深色介面 A 畫的，只取它的內容與排列，不取它的外觀。
- [ ] **Step 3：** 照定案示意稿 `docs/superpowers/mockups/return-estimate.html`（拿掉最上面示意用的工具列與 JS）寫模板；股票輸入框用 `<datalist>` 列出 `view.stocks`（代號＋名稱）；歷史資料準備中顯示 `progress` 的「已完成 X / Y 年」；不畫圖、不列每年表格。
- [ ] **Step 4：** 測試全過；`./mvnw test` 全過。
- [ ] **Step 5：請使用者在 8081 預覽操作**：選 0050 按「帶入」→ 看到期間與含息年化；改成自己填 8、持有 20 年、單筆 100,000 → 看到四個數字；手機寬度看選單在「更多」裡。
- [ ] **Step 6：** 給使用者看 diff，同意後 commit：`feat: 試算頁報酬計算機（DR-101、DR-102）`

### Task 9: 收尾

**Files:**
- Modify: `docs/spec.md`（版本說明註明已實作；第 9 節加「實作 DR-101、DR-102」打勾）、記憶交接筆記

- [ ] **Step 1：** `./mvnw test` 全過，回報測試數（目前 1084）。
- [ ] **Step 2：** 給使用者看 diff，同意後 commit：`docs: 報酬計算機實作完成（DR-101、DR-102）`
- [ ] **Step 3：** 提醒使用者：要在自己的 8080 用，執行 `docker compose up -d --build`（會跑 V24），第一次啟動後約 7 分鐘資料準備好。

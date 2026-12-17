# 提醒天數改成個人設定（DR-087）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把四個寫死的提醒天數（借款到期 30、對帳 30、配息未入帳 180、匯出與還原演練 365）改成設定頁可改的個人設定，預設值不變。

**Architecture:** 沿用 RateSetting：`RateKind` 新增四個 PERSONAL 種類與新單位 `DAYS`，V18 寫入全域預設列。`RateSettingService` 新增 `reminderDays(kind, fallback)`，四個 Service 改成從這裡取天數，查不到時用原本的常數當安全網。設定頁的種類下拉選單和個人費率表本來就是照 `RateKind.personalKinds()` 產生的，不用改結構。

**Tech Stack:** Java 21、Spring Boot、Thymeleaf、MySQL 8.4、Flyway、JUnit 5 + Testcontainers。

**Spec:** `docs/spec.md` 4.5-5、DR-087（v1.36）

## Global Constraints

- 不可改已執行過的 migration；新增 `V18__reminder_days.sql`。
- 天數只能是 1～3650 的整數（spec 4.5-5）。
- 每個 Repository 查詢都帶目前登入者的 `user_id`（沿用 `RateSettingRepository.findVisible`，不新增查詢）。
- Controller 與模板不計算；天數由 Service 給頁面。
- 不改既有測試的預期值，除非使用者同意（見文末「要你決定」）。
- 測試需要 Docker Desktop 開著（Testcontainers）。

## Review Focus

1. 使用者把天數設成未來生效的新版本：今天仍用舊值（`findEffective` 照生效日期挑）。Task 1 測試 `reminderDaysUsesVersionEffectiveToday`。
2. 輸入 1.5、0、3651、負數：要被擋，訊息說明範圍。Task 1 測試 `daysMustBeWholeNumberInRange`。
3. 模板上寫死的「超過 30 天沒有對帳」在使用者改成 60 天後會變錯字。Task 2 改成顯示實際天數，測試 `reconcileReminderUsesPersonalDays` 檢查 `AccountCard.reconcileDays()`。
4. 別的使用者設的天數不能影響我（查詢已帶 user_id）。Task 1 測試 `otherUsersDaysDoNotApply`。
5. DAYS 單位在設定頁顯示成「元」或「%」：`format` 要有 DAYS 分支。Task 1 測試 `daysShownWithUnit`。

---

### Task 1: 天數種類、V18 預設值、設定頁輸入與顯示

**Files:**
- Modify: `src/main/java/com/sideproject/stockledger/entity/RateKind.java`
- Create: `src/main/resources/db/migration/V18__reminder_days.sql`
- Modify: `src/main/java/com/sideproject/stockledger/service/RateSettingService.java`（`toStoredValue`、`format`、新增 `reminderDays`）
- Modify: `src/main/resources/templates/settings/rates.html:58`（提示文字）
- Test: `src/test/java/com/sideproject/stockledger/entity/RateKindTest.java`、`src/test/java/com/sideproject/stockledger/service/RateSettingServiceTest.java`

**Interfaces:**
- Produces:
  - `RateKind.Unit.DAYS`
  - `RateKind.LOAN_DUE_REMINDER_DAYS("借款到期提醒天數", PERSONAL, DAYS)`
  - `RateKind.RECONCILE_REMINDER_DAYS("對帳提醒天數", PERSONAL, DAYS)`
  - `RateKind.DIVIDEND_REMINDER_DAYS("配息未入帳提醒天數", PERSONAL, DAYS)`
  - `RateKind.BACKUP_REMINDER_DAYS("匯出與還原演練提醒天數", PERSONAL, DAYS)`
  - `public int RateSettingService.reminderDays(RateKind kind, int fallback)`：kind 不是 DAYS 單位就丟 `IllegalArgumentException`；取今天（`clock`）適用的值，沒有就回 `fallback`。

- [ ] **Step 1: 寫失敗的測試**

`RateKindTest`：
- `personalKinds` 的預期清單加上四個新種類。
- 新增 `daysKindsAreReminders`：`unit() == DAYS` 的種類恰好是上面四個。

`RateSettingServiceTest`（沿用該類別現有的登入使用者與 clock 設定方式）：
- `reminderDaysDefaultsFromSeed`：沒有個人版本時，四個種類的 `reminderDays(kind, -1)` 依序是 30、30、180、365（證明 V18 有寫入，沒用到 fallback）。
- `reminderDaysUsesPersonalVersion`：新增個人版本 `RECONCILE_REMINDER_DAYS` = 60、生效日今天 → `reminderDays` 回 60。
- `reminderDaysUsesVersionEffectiveToday`：個人版本 60、生效日明天 → 今天仍回 30。
- `otherUsersDaysDoNotApply`：另一個使用者設 60 → 我仍是 30。
- `daysMustBeWholeNumberInRange`：輸入 `0`、`3651`、`1.5`、`-1` 都丟 `RateValidationException`，訊息包含「1～3650 的整數」；輸入 `3650` 可以存。
- `daysShownWithUnit`：`currentTable()` 裡 `DIVIDEND_REMINDER_DAYS` 那列顯示 `"180 天"`。
- `reminderDaysRejectsNonDaysKind`：`reminderDays(BROKERAGE_DISCOUNT, 1)` 丟 `IllegalArgumentException`。

- [ ] **Step 2: 跑測試確認失敗**

Run: `./mvnw -q -o test -Dtest='RateKindTest,RateSettingServiceTest'`
Expected: 編譯失敗（找不到新種類）。

- [ ] **Step 3: 實作**

- `RateKind`：`Unit` 加 `DAYS`；四個新種類放在 `PLEDGE_TOPUP_DEFAULT` 後面，各附一行註解寫用在哪裡（spec 4.5-5 的表）。類別說明的 unit 那行補「DAYS 是天數，畫面顯示成『天』」。
- `V18__reminder_days.sql`：開頭註解寫「提醒天數改成個人設定（spec v1.36，DR-087）」。照 V17 的格式 INSERT 四筆全域列，`user_id` NULL、`effective_date` `'2000-01-01'`、`created_at` `'2026-12-16 00:00:00'`，值 30、30、180、365。note 分別寫「預設：借款到期前 30 天開始提醒」「預設：超過 30 天沒對帳就提醒」「預設：除息後 180 天內還沒記配息就提醒」「預設：超過 365 天沒匯出或演練還原就提醒」。`ck_rate_setting_loan` 不用改（這四種不綁借款）。
- `toStoredValue`：在 AMOUNT 分支前加 DAYS 分支：不是 1～3650 的整數就丟 `RateValidationException(kind.label() + "要是 1～3650 的整數（天）")`；通過就 `setScale(STORED_SCALE, HALF_UP)`，不 ÷ 100。
- `format`：DAYS 回 `format.format(value) + " 天"`。
- `reminderDays`：用 `findEffective(kind, LocalDate.now(clock))`，有值就 `intValueExact()`。
- `rates.html:58` 提示文字最後補一句：「提醒天數填整數，例如 30。」

- [ ] **Step 4: 跑測試確認通過**

Run: `./mvnw -q -o test -Dtest='RateKindTest,RateSettingServiceTest,RateSetting*'`
Expected: PASS。

- [ ] **Step 5: Commit**（先給使用者看 diff）

```bash
git add src/main/java/com/sideproject/stockledger/entity/RateKind.java src/main/resources/db/migration/V18__reminder_days.sql src/main/java/com/sideproject/stockledger/service/RateSettingService.java src/main/resources/templates/settings/rates.html src/test/java/com/sideproject/stockledger/entity/RateKindTest.java src/test/java/com/sideproject/stockledger/service/RateSettingServiceTest.java
git commit -m "feat: 提醒天數改成個人設定（DR-087）"
```

---

### Task 2: 四個 Service 改從設定取天數

**Files:**
- Modify: `src/main/java/com/sideproject/stockledger/service/LoanService.java:98, 1477`
- Modify: `src/main/java/com/sideproject/stockledger/service/TotalAssetsService.java:49, 67, 198`（建構子加 `RateSettingService`；`AccountCard` 加 `int reconcileDays`）
- Modify: `src/main/java/com/sideproject/stockledger/service/TradeService.java:85, 899`
- Modify: `src/main/java/com/sideproject/stockledger/service/DataBackupService.java:28, 36, 48, 65`（建構子加 `RateSettingService`）
- Modify: `src/main/resources/templates/assets/index.html:100`
- Test: `LoanServiceTest`、`TotalAssetsServiceTest`、`TradeServiceTest`、`DataBackupServiceTest`

**Interfaces:**
- Consumes: Task 1 的 `RateSettingService.reminderDays(RateKind, int)` 與四個 `RateKind`。
- Produces: `AccountCard.reconcileDays()`（模板用）。

- [ ] **Step 1: 寫失敗的測試**（每個都先用 `RateSettingService.addPersonalVersion` 設個人天數，生效日今天）

- `LoanServiceTest.dueReminderUsesPersonalDays`：設 `LOAN_DUE_REMINDER_DAYS` = 10，借款 20 天後到期 → 不提醒；改成 5 天後到期 → 提醒。
- `TotalAssetsServiceTest.reconcileReminderUsesPersonalDays`：設 `RECONCILE_REMINDER_DAYS` = 60，期初 31 天前 → `reconcileOverdue()` 是 false，`reconcileDays()` 是 60；期初 61 天前 → true。
- `TradeServiceTest.dividendReminderUsesPersonalDays`：設 `DIVIDEND_REMINDER_DAYS` = 30，除息日 40 天前、還沒記配息 → 不在建議清單；除息日 20 天前 → 在清單。
- `DataBackupServiceTest.backupReminderUsesPersonalDays`：設 `BACKUP_REMINDER_DAYS` = 30，上次匯出 31 天前 → `exportNotice()` 包含「超過 30 天沒有匯出」；上次匯出 20 天前 → null。演練提醒同樣一組。

- [ ] **Step 2: 跑測試確認失敗**

Run: `./mvnw -q -o test -Dtest='LoanServiceTest,TotalAssetsServiceTest,TradeServiceTest,DataBackupServiceTest'`
Expected: 新測試 FAIL（仍用寫死的天數），其他 PASS。

- [ ] **Step 3: 實作**

- 四個常數改名成 `DEFAULT_...`（值不變），註解寫「資料庫查不到時的保底值（DR-087）」；用到的地方改成 `rateSettings.reminderDays(RateKind.X, DEFAULT_...)`。每次頁面計算只取一次，不要在迴圈裡重複查。
- `assets/index.html:100` 改成 `th:text="|超過 ${a.reconcileDays()} 天沒有對帳，記得輸入實際餘額|"`。
- `DataBackupService` 的兩句提醒改成 `"超過 " + days + " 天沒有匯出了；建議定期匯出"`、`"超過 " + days + " 天沒有演練還原了；建議定期演練"`。「還沒匯出過」那兩句不動。

- [ ] **Step 4: 跑全部測試**

Run: `./mvnw -q -o clean test`（背景執行，約數分鐘）
Expected: 全部 PASS（原本 942 個加上新測試）。

- [ ] **Step 5: Commit**（先給使用者看 diff）

```bash
git add <上面列的檔案>
git commit -m "feat: 借款到期、對帳、配息、備份提醒改用設定的天數（DR-087）"
```

收尾：spec 第 9 節「實作 DR-087」打勾，版本說明 v1.36 改成已實作；白板加一張完成卡。V18 不套用到使用者的 Docker。

---

## 要你決定

`DataBackupServiceTest.java:143` 現在斷言「超過一年沒有匯出」。天數可以改之後，固定寫「一年」會跟設定不符，所以 Task 2 要把句子改成「超過 365 天沒有匯出了」，**這會改到既有測試的預期值**。建議：同意修改。

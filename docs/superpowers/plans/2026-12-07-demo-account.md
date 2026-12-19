# 展示帳號（demo，還原快照版）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal：** 展示帳號不受登入鎖定，登入頁顯示它的帳號密碼；雲端每天 04:00 在單一資料庫交易內，把展示帳號的資料還原成快照。

**Architecture：** 分成兩塊。
- **Java（app）**：只改三處。`DemoAccount` 是開關；登入鎖定的兩個地方加例外；登入頁加一段提示。
- **雲端的 `demo-reset` 容器**：寫法照 backup 容器。腳本 `docker/demo-reset.sh` 用 `mysqldump --where` 匯出展示帳號的快照；每天在一個交易內刪除展示帳號的資料、倒回快照、清掉鎖定。

**Tech Stack：** Java 21、Spring Boot 4.1.1、Spring Security、Thymeleaf、JUnit 5、Testcontainers MySQL 8.4、POSIX sh、mysql:8.4 映像裡的 mysql/mysqldump 指令。

**Spec：** `docs/superpowers/specs/2026-12-07-demo-account-design.md`（另見 `docs/spec.md` 7.3-5、DR-077、DR-079）

## Global Constraints

- 套件 `com.sideproject.stockledger`。Controller 不可直接呼叫 Repository；Controller 與模板不做計算。
- `DEMO_USERNAME`、`DEMO_PASSWORD` 預設是空字串。本機不設定時，行為必須和現在完全一樣。
- 不新增 migration，不新增套件或映像（`demo-reset` 用 `mysql:8.4`）。
- 密碼從環境變數讀，不寫進腳本或指令參數：mysql 用 `MYSQL_PWD`，照 backup 容器的做法。
- 快照資料夾 `demo/` 列進 `.gitignore`，不可 commit。
- 註解與訊息用繁體中文。每個 Task 做完先跑 `./mvnw -q test`；給使用者看過、同意後才 commit；不要 push。

## Review Focus

1. **`DEMO_USERNAME` 指到管理者帳號或不存在的帳號**：腳本必須拒絕匯出和還原，而且不刪任何資料 → Task 2 Step 3 的 (e)。
2. **快照檔壞掉或倒不進去**（例如 migration 之後欄位不同）：資料要維持原樣，不能只剩一半 → Task 2 Step 3 的 (d)。
3. **還原時另一個帳號和共用資料被動到**：`alice` 的資料和 `stock_price` 的筆數要完全不變 → Task 2 Step 3 的 (c)。
4. **還原時有人同時寫入**：寫入的那個請求要等一下，不能失敗或讀到一半 → Task 2 Step 3 的 (f)。
5. **本機誤開功能**：沒設環境變數時，鎖定和登入頁都不能改變；本機的 compose 不能多出 `demo-reset` → Task 1 的關閉測試，以及 Task 2 Step 4 的 `docker compose config --services`。

---

### Task 1：DemoAccount、登入鎖定例外、登入頁提示（Java）

**Files：**
- Create：`src/main/java/com/sideproject/stockledger/security/DemoAccount.java`
- Modify：`src/main/java/com/sideproject/stockledger/security/LoginAttemptListener.java`（`onFailure`）
- Modify：`src/main/java/com/sideproject/stockledger/security/AppUserDetails.java`（新增建構子 `AppUserDetails(AppUser user, LocalDateTime now, boolean ignoreLock)`；原本的兩參數建構子改成呼叫它，傳 false）
- Modify：`src/main/java/com/sideproject/stockledger/security/AppUserDetailsService.java`（傳入 `ignoreLock = demo.isDemo(user.getUsername())`）
- Modify：`src/main/java/com/sideproject/stockledger/controller/LoginController.java`、`src/main/resources/templates/login.html`
- Modify：`src/main/resources/application.properties`
- Test：
  - `src/test/java/com/sideproject/stockledger/security/DemoLockoutTest.java`
  - `src/test/java/com/sideproject/stockledger/security/DemoDisabledTest.java`

**Interfaces：**
- Produces（`DemoAccount`，`@Component`，從 `@Value("${app.demo.username:}")`、`@Value("${app.demo.password:}")` 讀值）：
  - `boolean enabled()`：username 不是空白就回 true。
  - `boolean isDemo(String rawUsername)`：用 `AppUser.normalizeUsername` 正規化後比對；功能關閉時一律 false。
  - `String username()`、`String password()`。
- `LoginController.login(Model model)`：`demo.enabled()` 時放入 `demoUsername`、`demoPassword`，關閉時不放。
- 模板放在 `<form>` 上面，`th:if="${demoUsername}"`，樣式沿用 `alert alert-info`，不新增 CSS。文字：

  > 想先看看？用展示帳號登入：帳號 `<code th:text="${demoUsername}">` 密碼 `<code th:text="${demoPassword}">`（資料每天自動恢復）

- `application.properties` 新增：
  - `app.demo.username=${DEMO_USERNAME:}`
  - `app.demo.password=${DEMO_PASSWORD:}`

- [ ] **Step 1：寫失敗的測試** `DemoLockoutTest`
  - 設定：`@SpringBootTest @ActiveProfiles("test") @Import(TestcontainersConfig.class) @AutoConfigureMockMvc`，`@TestPropertySource(properties = {"app.demo.username=demo", "app.demo.password=demo-pass-123"})`。用 `formLogin()` 的寫法照專案現有的鎖定測試。
  - `demoNeverLocks`：建一般使用者 `demo`，錯密碼 6 次後，正確密碼登入成功（轉址到 `/`）；資料庫 `failed_login_count == 0`、`locked_until` 是 null。
  - `demoAlreadyLockedStillLogsIn`：把 `demo` 的 `locked_until` 直接設成一小時後，正確密碼登入仍然成功。
  - `otherUsersStillLock`：`alice` 錯 5 次後，正確密碼也登不進去（結果照現有鎖定測試的寫法判斷）。
  - `loginPageShowsDemo`：GET `/login`，內容包含 `demo` 和 `demo-pass-123`。
- [ ] **Step 2：寫失敗的測試** `DemoDisabledTest`（不設 `app.demo.*`）
  - `demoNameLocksWhenOff`：叫 `demo` 的帳號錯 5 次後被鎖。
  - `loginPageHidesDemo`：GET `/login` 的內容不包含「展示帳號」。
- [ ] **Step 3：執行測試，確認失敗**
  - Run：`./mvnw -q test -Dtest='Demo*Test'`
  - Expected：`demoNeverLocks`、`demoAlreadyLockedStillLogsIn`、`loginPageShowsDemo` 失敗；`DemoDisabledTest` 通過，因為現在的行為本來就是這樣。
- [ ] **Step 4：照 Interfaces 實作**
- [ ] **Step 5：執行，確認全部通過**
  - Run：`./mvnw -q test -Dtest='Demo*Test'`，再跑 `./mvnw -q test`
  - Expected：全部 PASS。
- [ ] **Step 6：給使用者看，同意後 commit**：`feat: 展示帳號不受登入鎖定、登入頁顯示帳密（DR-079）`

### Task 2：demo-reset 腳本與雲端容器

**Files：**
- Create：`docker/demo-reset.sh`
- Modify：`docker-compose.prod.yml`（新增 `demo-reset` 服務；app 的 environment 加 `DEMO_USERNAME`、`DEMO_PASSWORD`）
- Modify：`.env.example`（雲端區塊加 `DEMO_USERNAME`、`DEMO_PASSWORD`）、`.gitignore`（加 `demo/`）
- Create：`docs/demo.md`（怎麼建立展示帳號、怎麼做快照、怎麼確認還原、migration 後要重做快照）

**Interfaces（腳本行為）：**
- 環境變數：
  - `MYSQL_PWD`：root 密碼
  - `DB_HOST`：預設 `db`
  - `DB_NAME`：預設 `stock_manager`
  - `DEMO_USERNAME`
  - `DEMO_TIME`：預設 `0400`
  - `SNAPSHOT`：預設 `/demo/demo-snapshot.sql`
- 個人資料表清單寫在腳本開頭一個變數，順序依照 FK：

  ```
  cash_account loan recurring_item rate_setting trade trade_revision pledge_collateral source_allocation cash_movement cash_movement_revision split_alert_dismissal auto_split_record
  ```

- 共用函式 `demo_id`：
  - 用 `SELECT id, role FROM app_user WHERE username = '<DEMO_USERNAME>'` 查出 id。查不到，或 role 不是 `USER`，就印錯誤訊息並 `return 1`。
  - `DEMO_USERNAME` 只能包含英數字、`_`、`-`、`.`（用 `case` 檢查），避免 SQL 字串被注入。
- `sh demo-reset.sh snapshot`：
  - 執行 `mysqldump -h $DB_HOST -u root --no-create-info --skip-triggers --skip-add-locks --skip-disable-keys --complete-insert --single-transaction --set-gtid-purged=OFF --default-character-set=utf8mb4 --where="user_id=<id>" $DB_NAME <tables>`。
  - 先寫到 `$SNAPSHOT.tmp`，最後一行是 `-- Dump completed` 才改名成 `$SNAPSHOT`。
- `sh demo-reset.sh restore`：
  - 組出一份 SQL，用一次 `mysql` 執行完：

    ```
    SET FOREIGN_KEY_CHECKS=0;
    START TRANSACTION;
    DELETE FROM <每張表> WHERE user_id = <id>;    -- 清單反過來刪
    <快照內容>
    UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE id = <id>;
    COMMIT;
    ```

  - 快照內容不能自己 commit。如果 mysqldump 的輸出有 `SET autocommit` 或 `COMMIT`，要先用 `grep -v` 拿掉，並在 ledger 記錄 `Ruling:`。
  - `mysql` 回傳失敗時，印出「還原失敗，展示帳號維持原樣」。交易沒有 commit，連線結束時會自動 rollback。
  - 沒有快照檔時，只印一行說明，然後 `return 0`。
- 沒有參數時（容器的預設模式）：
  - 照 backup.sh 的 `due()` 寫法，每天 `DEMO_TIME` 起 10 分鐘內 restore 一次（週末也做），用 `/demo/.restored` 記錄當天做過了。
  - `DEMO_USERNAME` 是空的，就印一行後一直 sleep，不做任何事。
- compose 新增 `demo-reset` 服務：
  - `image: mysql:8.4`、`restart: unless-stopped`、`depends_on: db (service_healthy)`。
  - environment：`MYSQL_PWD: ${DB_ROOT_PASSWORD}`、`DEMO_USERNAME: ${DEMO_USERNAME:-}`、`TZ: Asia/Taipei`。
  - volumes：`${DEMO_DIR:-./demo}:/demo`、`./docker/demo-reset.sh:/demo-reset.sh:ro`。
  - entrypoint 和 backup 一樣，先轉 LF：`tr -d '\r' < /demo-reset.sh > /tmp/demo-reset.sh && exec sh /tmp/demo-reset.sh`。手動執行時用 `docker compose ... exec demo-reset sh /tmp/demo-reset.sh snapshot`。

- [ ] **Step 1：寫 `docker/demo-reset.sh`**，照上面的 Interfaces。
- [ ] **Step 2：在 compose、`.env.example`、`.gitignore` 加設定**；寫 `docs/demo.md`。
- [ ] **Step 3：在本機用臨時資料庫驗證**，照備份加密時的做法：
  - 準備：`docker compose run --rm --no-deps`，用 mysql:8.4 搭配本機的 db，把最新的備份解密倒進臨時資料庫 `demo_test`，以 `DB_NAME=demo_test` 執行。在 `demo_test` 裡把 `test` 帳號（USER）當成展示帳號，`DEMO_USERNAME=test`。
  - (a) `snapshot` 會產生檔案，最後一行是 `-- Dump completed`。
  - (b) 刪掉 `test` 的一筆交易、新增一筆資金異動、把 `locked_until` 設成未來的時間，然後 `restore`。結果：每張表 `test` 的列數和每一列的 id 都和 snapshot 時相同，`locked_until` 是 NULL。
  - (c) `admin` 每張表的列數，以及 `stock_price`、`rate_setting WHERE user_id IS NULL` 的筆數，restore 前後完全相同。
  - (d) 把快照檔最後加一行壞掉的 SQL，再 `restore`。結果：命令報錯，`test` 的資料和執行前一樣，不會變成空的。
  - (e) `DEMO_USERNAME=admin` 執行 snapshot 和 restore，兩者都拒絕，資料不變。`DEMO_USERNAME="x' OR '1'='1"` 也被拒絕。
  - (f) 在快照裡插入 `DO SLEEP(5)` 模擬很慢的還原，同時用另一個連線對 `test` 做一筆 `INSERT INTO cash_movement`。結果：那筆 INSERT 會等到 restore commit 才完成，不會出錯；之後再 restore 一次，這筆就會被清掉。
  - 驗證完 `DROP DATABASE demo_test`，刪掉臨時快照。
- [ ] **Step 4：確認 compose 設定**
  - Run：`SITE_DOMAIN=x.duckdns.org docker compose -f docker-compose.yml -f docker-compose.prod.yml config --services`，Expected 包含 `demo-reset`。
  - Run：`docker compose config --services`，Expected 不包含 `demo-reset`（本機沒有）。
- [ ] **Step 5：給使用者看，同意後 commit**：`feat: 雲端展示帳號每天 04:00 還原快照（DR-082）`

### Task 3：規格

**Files：**
- Modify：`docs/spec.md`

- [ ] **Step 1：改規格**
  - 版本 v1.33：展示帳號（7.3-5、DR-082）。
  - 7.3-5 補上：
    - 展示帳號由管理者手動建立；每天 04:00 還原快照，只動展示帳號的資料。
    - 還原在單一資料庫交易內完成，訪客不會看到一半的資料；剛好在還原時存檔的請求會等還原完成再寫入。
    - migration 改到個人資料表後，要重新做快照。
  - DR-082：
    - 決定：用還原快照的方式每天重設；還原時刪除展示帳號自己的資料，這是「不硬刪除」規則唯一的例外；日期固定在做快照的時候，資料太舊時重新做快照。
    - 原因：沿用同一套程式和熟悉的備份還原，程式最少；資料是在畫面上輸入的，數字和程式算的一致。
    - 放棄的選項：程式每天自動產生假資料（程式量是好幾倍）、還原整個資料庫（會把共用股價和管理者的修改一起倒回去）。
  - 第 9 節：`- [x] 實作展示帳號（DR-079、DR-082）`；新增 `- [ ] 部署後：建立 demo、輸入假資料、做快照`。
- [ ] **Step 2：給使用者看，同意後 commit**：`docs: 展示帳號改為每天還原快照（DR-082）`

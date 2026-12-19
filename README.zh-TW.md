<div align="center">

# 台股投資管理系統（stock-ledger）

**自己架設的台股帳本：記錄持股，也記錄買股票的錢從哪裡借來**

[![CI](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-green)
![MySQL 8.4](https://img.shields.io/badge/MySQL-8.4-orange)
![License: MIT](https://img.shields.io/badge/License-MIT-lightgrey)

[English](README.md) | 繁體中文

[功能](#功能) • [快速開始](#快速開始) • [設計](#設計) • [已知限制](#已知限制) • [文件](#文件)

</div>

stock-ledger 記錄台股持股，以及買股票用的借款（股票質押、信貸）。每個月回答兩個問題：

1. **借來的錢變成了什麼？現在值多少？**
2. **固定收入付得起利息和固定支出嗎？**

你只要記交易、借款和現金異動；股價、配息和公司事件由系統從官方交易所抓，其他數字都由系統算。每個人只看得到自己的資料。

## 功能

**你的資產**

- **總覽**：淨資產、這個月的變動拆解（股價漲跌、已實現損益、配息、利息、存入、花費）、股票報酬率、年化報酬率（XIRR），以及借款投資扣掉利息後淨賺多少。
- **股票**：持股、成本、未實現損益、已收和預估的配息。買賣自動算手續費、證交稅、二代健保，也可以改成券商對帳單上的實際金額。
- **資金來源**：股票質押與信貸，利息逐日計算，支援每月攤還與到期一次還。維持率太低會提醒，並算出要補多少。
- **總資產**：資產配置排名和淨資產走勢圖。現金帳戶餘額由事件推算，可以和銀行對帳。
- **固定收支與現金流**：每月固定的收入、支出自動入帳，並預估未來 12 個月的現金流。

**公司事件**

- **分割與反分割**：照證交所、櫃買中心的公告自動記，質押的擔保股數一起調整；公告需要你處理時會提醒。
- **減資**：照股東通知書填換發比例和每股退還現金。退款進交割帳戶、總成本扣掉退款。持有的股票減資恢復買賣時，總覽會提醒你記一筆。

**工具與資料**

- **報酬計算機**：推估單筆投入加每月定期定額的結果。可以帶入一檔股票上市以來的含息年化報酬率，已調整除權息、分割、反分割、面額變更與減資。
- **股價與配息**：每個平日 14:10（台北時間）自動抓收盤價、除權息與分割公告。
- **資料在你手上**：原始資料可以匯出成 CSV（打包成 zip），並定期自動做加密備份。
- **第一次使用引導**：一步一步帶你填期初的帳戶、借款和持股。

股價與公司事件只來自臺灣證券交易所與證券櫃檯買賣中心的公開資料，不由 AI 抓價或推估。支援上市、上櫃的一般股票、ETF 與債券 ETF。

## 快速開始

### 需要

- [Docker Desktop](https://www.docker.com/products/docker-desktop/)（或 Docker Engine 加 Compose）

### 用 Docker 執行

1. 複製設定檔，把裡面的密碼和金鑰全部改掉。

   ```powershell
   Copy-Item .env.example .env
   ```

   macOS／Linux 用 `cp .env.example .env`。

   > [!IMPORTANT]
   > `ADMIN_PASSWORD` 至少 8 個字元，否則第一次啟動時程式無法啟動。`.env` 不可以 commit，它已經列在 `.gitignore`。

2. 啟動程式和資料庫。第一次要下載映像檔並編譯，會花幾分鐘。

   ```powershell
   docker compose up -d --build
   ```

3. 打開 http://localhost:8080 ，用 `.env` 的 `ADMIN_USERNAME`、`ADMIN_PASSWORD` 登入。

> [!TIP]
> 系統只在資料庫還沒有任何使用者時，用這組帳密建立管理者；之後改 `.env` 不會改到已經建立的帳號。

第一次啟動會先抓股票清單，再在背景準備報酬計算機要用的歷史資料，大約 15 分鐘；這段時間其他功能都可以照常使用。

查看紀錄、停止：

```powershell
docker compose logs -f app
```

```powershell
docker compose down
```

停止後資料保留在 `db-data` volume，不會消失。

### 更新到新版

拉下新的程式碼，再執行一次 `docker compose up -d --build`。資料庫的變更會在程式啟動時自動套用。

### 跑測試

整合測試會用 Testcontainers 啟動真的 MySQL，所以 Docker 要先開著。

```powershell
.\mvnw.cmd test
```

macOS／Linux 用 `./mvnw test`。

## 設計

| 類別 | 使用 |
| --- | --- |
| 後端 | Java 21、Spring Boot 4、Spring Security、Spring Data JPA |
| 畫面 | Thymeleaf（伺服器端產生頁面）與 Chart.js，不用前端框架 |
| 資料庫 | MySQL 8.4，schema 用 Flyway 管理 |
| 測試 | JUnit 5、MockMvc、Testcontainers |
| 部署 | Docker Compose；雲端展示站可另外加 Caddy 提供 HTTPS |

整個程式都遵守這些規則：

- **分層**：`controller` → `service` → `repository`。Controller 不直接存取 Repository，畫面也不做計算。
- **公式是純 Java**：手續費、稅、利息、分期攤還、維持率、XIRR、公司事件和報酬推估都寫成 `calculator` 套件裡的類別，不依賴 Spring，每個都有單元測試。
- **金額精確**：金額、利率、股價一律用 `BigDecimal`，每次除法都指定進位方式。費率和門檻依生效日期從資料表讀取，不寫死在程式裡。
- **只存事件**：只儲存原始事件，持股、餘額、報酬率都由事件推算。作廢用旗標，每次修改都保留舊版本。
- **用 50 年以上**：日期用 `DATE` 或 `DATETIME`，不用 `TIMESTAMP`（2038 年上限）。執行過的 migration 不修改，schema 每次變更都是新的 migration。
- **使用者隔離**：每個查詢都限定為目前登入者；使用者 id 只從 Spring Security 取得，不接受畫面傳來的值。密碼用 BCrypt 加密。
- **預設只在本機**：程式（8080）和 MySQL（3307）都只綁定 `127.0.0.1`。要從外面連，請在前面加 HTTPS 反向代理。

### 備份

`backup` 容器在週一到週五 14:10 檢查資料庫，資料有變動才寫一份加密備份，預設保留 30 份。設定和還原步驟見 [docs/backup.md](docs/backup.md)。

> [!WARNING]
> `BACKUP_PASSPHRASE` 一定要存在密碼管理器。沒有它，備份就還原不了。

## 已知限制

- **減資的數字要自己填。** 官方的減資表只有日期和價格，沒有換發比例和退款，所以要照股東通知書填；系統會提醒，但不會猜。
- **不足一股折發的現金不會自動記。** 反分割或減資後，不足一股的部分發行機構會折成現金發還；收到時請記成一筆現金異動。
- **報酬計算機的歷史有固定起點**：上市 ETF 2004-02-11、上櫃 ETF 2008-01-01、上市股票 2011-01-01、上櫃股票 2013-01-01。比這更早上市的（例如 0050）從起點開始算，畫面會加註。
- **櫃買中心的面額變更與上櫃 ETF 反分割**沒有官方歷史表，報酬計算機沒有納入；上櫃的結果會加註。
- 還不支援合併、下市、改代號。
- 不支援興櫃、權證、可轉債和外國股票。
- 推估不含手續費、稅與二代健保。過去績效不代表未來。

## 文件

- [docs/spec.md](docs/spec.md)：規格書，包含計算公式、進位規則與決策紀錄（第 8 節）
- [docs/backup.md](docs/backup.md)：備份與還原
- [docs/admin-recovery.md](docs/admin-recovery.md)：唯一的管理者忘記密碼時怎麼救回來
- [docs/demo.md](docs/demo.md)：雲端展示站，以及每天自動還原的展示帳號
- [CLAUDE.md](CLAUDE.md)：開發規則（架構、計算、資料庫、安全）

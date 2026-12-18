# 台股投資管理系統（stock-ledger）

[English](README.md) | 繁體中文

[![CI](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml)

記錄台股持股、股票質押借款與信貸，自動算出淨資產、報酬率與追繳風險的個人理財 Web 系統。

## 功能

- **總覽**：淨資產、每月淨資產變動拆解、報酬率、借款投資淨賺多少
- **股票**：持股、成本、損益、配息預估；買賣自動計算手續費、證交稅、二代健保
- **資金來源**：股票質押與信貸（每月攤還、到期一次還），利息逐日計算，顯示質押維持率
- **總資產／現金帳戶**：各帳戶餘額由交易事件推算，可以對帳
- **固定收支**：每月固定的收入、支出自動入帳
- **股價與除權息**：每個交易日自動從證交所、櫃買中心抓收盤價、除權息與股票分割公告
- **多使用者**：每個人只看得到自己的資料；初次登入有引導流程，帶你填期初資料

## 技術

| 類別 | 使用 |
| --- | --- |
| 後端 | Java 21、Spring Boot 4、Spring Security、Spring Data JPA |
| 畫面 | Thymeleaf（伺服器端產生頁面，不用前端框架） |
| 資料庫 | MySQL 8.4、Flyway（schema 版本控管） |
| 測試 | JUnit 5、Testcontainers（整合測試用真的 MySQL） |
| 部署 | Docker、Docker Compose |

## 設計重點

- **分層**：`controller` → `service` → `repository`。Controller 不直接存取 Repository，畫面也不做計算，數字全由 Service 算好。
- **公式獨立**：手續費、利息、分期攤還、維持率等公式寫成 `calculator` 套件裡的純 Java 類別，不依賴 Spring，每個都有單元測試。
- **金額精確**：金額、利率、股價一律用 `BigDecimal`，每次除法都指定進位方式；費率依生效日期從資料表讀取，不寫死在程式裡。
- **只存事件**：只儲存原始交易事件，持股、餘額、報酬率都即時推算。作廢用旗標，修改前先保留舊版本，可以完整追溯。
- **長期使用**：日期不用 `TIMESTAMP`（2038 年上限）；schema 只透過新增 Flyway migration 變更。

## 快速開始

需要：Docker Desktop。

1. 複製設定檔，把裡面的密碼和金鑰改掉（`.env` 不可 commit）。`ADMIN_PASSWORD` 至少 8 個字元，否則第一次啟動時程式無法啟動。

   Windows（PowerShell）：

   ```powershell
   Copy-Item .env.example .env
   ```

   macOS／Linux：

   ```bash
   cp .env.example .env
   ```

2. 啟動程式和資料庫。第一次要下載映像檔並編譯，會花幾分鐘：

   ```powershell
   docker compose up -d --build
   ```

3. 打開 http://localhost:8080 ，用 `.env` 的 `ADMIN_USERNAME`／`ADMIN_PASSWORD` 登入。系統只在資料庫還沒有任何使用者時，用這組帳密建立管理者；之後改 `.env` 不會改到已經建立的帳號。

查看紀錄、停止：

```powershell
docker compose logs -f app
```

```powershell
docker compose down
```

停止後資料保留在 `db-data` volume，不會消失。

## 安全與部署

- 8080（程式）和 3307（MySQL）都只綁定 `127.0.0.1`，不直接對外開放；要從外面連，請在前面加 HTTPS 反向代理。
- 帳密和金鑰只放在 `.env`，已列在 `.gitignore`。
- 密碼用 BCrypt 加密；每個查詢都限定為目前登入者的資料。

## 備份

`backup` 容器在週一到週五 14:10 檢查資料，有變動才備份到 `./backups`（預設保留 30 份）。備份位置、保留份數和還原步驟見 [docs/backup.md](docs/backup.md)。

## 測試

整合測試會用 Testcontainers 啟動 MySQL，所以 Docker 要先開著：

```powershell
.\mvnw.cmd test
```

## 文件

- [docs/spec.md](docs/spec.md)：規格書，包含計算公式、進位規則與決策紀錄（第 8 節）
- [docs/backup.md](docs/backup.md)：備份與還原
- [CLAUDE.md](CLAUDE.md)：開發規則（架構、計算、資料庫、安全）

## 資料來源

股價、除權息與股票分割只來自臺灣證券交易所與證券櫃檯買賣中心的公開資料，不由 AI 抓價或推估。支援上市、上櫃的一般股票、ETF 與債券 ETF；不支援興櫃、權證和可轉債。

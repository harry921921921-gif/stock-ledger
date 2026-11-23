# 資料備份與還原（spec 7.2、DR-060）

## 每天自動備份

`docker compose up -d --build` 會一起啟動 `backup` 容器（和資料庫同一個 mysql:8.4 映像檔，不另裝套件）：

- 每天 3 點（台灣時間）以後，如果當天還沒有備份，就備份一次；容器剛啟動時，最近 24 小時沒有備份也會先備份一次（家裡電腦不會一直開機）。
- 備份檔：`backups/stock_manager-YYYYMMDD-HHMM.sql.gz`（`backups/` 已列在 `.gitignore`，**不可 commit**，裡面有所有使用者的資料與密碼雜湊）。
- 只保留 30 天。
- 要放雲端硬碟：在 `.env` 加 `BACKUP_DIR=雲端硬碟同步的資料夾路徑`（例如 `D:/GoogleDrive/stock-ledger-backups`），再 `docker compose up -d`。
- 看備份有沒有成功：`docker compose logs backup`。

## 還原

1. 先停掉程式，避免還原時有人寫入：`docker compose stop app`
2. 把備份倒回資料庫（換成要還原的檔名）：

   ```bash
   gunzip -c backups/stock_manager-20261119-0300.sql.gz | docker compose exec -T db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" stock_manager'
   ```

3. 再啟動程式：`docker compose start app`

## 每年演練一次還原（spec 7.2）

不要動到正式資料：倒進另一個資料庫，比對筆數後刪掉。

```bash
docker compose exec -T db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "CREATE DATABASE restore_drill"'
gunzip -c backups/最新的備份.sql.gz | docker compose exec -T db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" restore_drill'
docker compose exec -T db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -e "SELECT COUNT(*) FROM restore_drill.trade; SELECT COUNT(*) FROM stock_manager.trade"'
docker compose exec -T db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "DROP DATABASE restore_drill"'
```

2026-11-19 在測試資料庫演練過：備份 37 KB，倒進 `restore_drill` 後交易 7 筆、借款 4 筆和原本一樣。

## 在設定頁看備份、記演練、匯出（DR-067）

設定 → 「資料與備份」（`/settings/data`）：

- 每次備份完（成功或失敗），備份容器會在資料庫的 `backup_log` 表記一筆；管理者在這頁看上次成功的備份與最近 10 次紀錄。超過 2 天沒有成功的備份會紅字提醒。
- 演練完上面的「每年演練一次還原」，管理者在這頁按「記下今天做過還原演練」（可寫備註，例如筆數）。超過一年沒有演練會提醒。
- 每個人可以「下載我的資料（zip）」：每張表一個 CSV（UTF-8，Excel 打得開），只有自己的資料。管理者另外可以「下載全部使用者的資料」（帳號清單不含密碼）。建議每年匯出一次，另外存一份；超過一年沒有匯出會提醒。
- 「立即備份」沒有做：程式的容器裡沒有 mysqldump，要馬上備份就重啟備份容器（`docker compose restart backup`，最近 24 小時沒有備份就會先備份一次）。

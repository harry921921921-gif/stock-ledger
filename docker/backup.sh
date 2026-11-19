#!/bin/sh
# 每日資料庫備份（spec 7.2、DR-060）：在 docker compose 的 backup 容器裡執行（和資料庫同一個 mysql:8.4 映像檔，不另裝套件）。
# - 每天 BACKUP_HOUR 點（台灣時間）以後，如果今天還沒有備份，就 mysqldump 一份壓縮檔到 /backups。
# - 容器剛啟動時，如果最近 24 小時沒有備份，先備份一次（家裡電腦不會一直開機）。
# - 只保留 BACKUP_KEEP_DAYS 天（預設 30 天）。
# - 先寫成 .tmp，成功才改名，避免留下壞掉的備份檔。
# 密碼從環境變數 MYSQL_PWD 讀（docker-compose.yml 由 .env 帶入），不寫在這裡。
set -u
DB_HOST="${DB_HOST:-db}"
DB_NAME="${DB_NAME:-stock_manager}"
KEEP_DAYS="${BACKUP_KEEP_DAYS:-30}"
HOUR="${BACKUP_HOUR:-3}"
DIR=/backups

backup() {
	stamp=$(date +%Y%m%d-%H%M)
	file="$DIR/${DB_NAME}-${stamp}.sql.gz"
	if mysqldump -h "$DB_HOST" -u root --single-transaction --routines --triggers --set-gtid-purged=OFF \
			--default-character-set=utf8mb4 "$DB_NAME" | gzip > "$file.tmp" && [ -s "$file.tmp" ]; then
		mv "$file.tmp" "$file"
		echo "$(date '+%F %T') 備份完成：$file"
	else
		rm -f "$file.tmp"
		echo "$(date '+%F %T') 備份失敗，10 分鐘後再試" >&2
		return 1
	fi
	# 超過保留天數的備份刪掉（只刪這個資料庫的備份檔）
	find "$DIR" -name "${DB_NAME}-*.sql.gz" -mtime +"$KEEP_DAYS" -exec rm -f {} \;
}

has_backup_today() {
	ls "$DIR/${DB_NAME}-$(date +%Y%m%d)-"*.sql.gz >/dev/null 2>&1
}

has_recent_backup() {
	[ -n "$(find "$DIR" -name "${DB_NAME}-*.sql.gz" -mmin -1440 2>/dev/null | head -n 1)" ]
}

mkdir -p "$DIR"
has_recent_backup || backup
while true; do
	if [ "$(date +%H | sed 's/^0//')" -ge "$HOUR" ] && ! has_backup_today; then
		backup
	fi
	sleep 600
done

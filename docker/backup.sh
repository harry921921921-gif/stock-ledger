#!/bin/sh
# 資料庫備份（spec 7.2、DR-060、DR-069）：在 docker compose 的 backup 容器裡執行（和資料庫同一個 mysql:8.4 映像檔，不另裝套件）。
# - 只在週一到週五 BACKUP_TIME（預設 1410，台灣時間，和抓股價同一個時間）那 10 分鐘內檢查一次；其他時間、假日、容器啟動時都不備份。
# - 檢查時比對使用者資料的指紋（CHECKSUM TABLE）：和上次成功備份時一樣就不備份；有變（交易、收支、借款、帳戶、設定…）才備份。
#   股票清單、股價、除權息、抓價紀錄、備份紀錄是每天會變的共用資料或紀錄，不算進指紋，不然每天都會備份。
# - 只保留最近 BACKUP_KEEP 份（預設 30 份）。用份數不用天數：很久沒記帳時也不會把舊備份全部刪光。
# - 先寫成 .tmp，成功才改名，避免留下壞掉的備份檔。
# - 每次備份完（成功或失敗）在資料庫的 backup_log 記一筆（DR-067）；沒變動跳過的不記。
# - 備份檔用 gpg 加密（AES-256，密碼 BACKUP_PASSPHRASE；spec 7.3-9、DR-080）後才放進資料夾，資料夾裡不會出現沒加密的備份。
#   寫完會試解一次，確認解得開、mysqldump 也有跑完，才算成功。沒設 BACKUP_PASSPHRASE 就不備份、記一筆失敗，絕不存成明文。
# 密碼從環境變數 MYSQL_PWD、BACKUP_PASSPHRASE 讀（docker-compose.yml 由 .env 帶入），不寫在這裡；
# 交給 gpg 時走 stdin 或檔案描述子，不放在指令參數裡（參數會出現在程序列表）。
set -u
DB_HOST="${DB_HOST:-db}"
DB_NAME="${DB_NAME:-stock_manager}"
KEEP="${BACKUP_KEEP:-30}"
AT="${BACKUP_TIME:-1410}"
DIR=/backups
FINGERPRINT="$DIR/.${DB_NAME}-fingerprint"
CHECKED="$DIR/.${DB_NAME}-checked"
# 不算進指紋的表（共用資料與紀錄）
EXCLUDED="'stock','stock_price','dividend','price_update_log','backup_log'"

# 每次備份完在 backup_log 記一筆（DR-067），設定頁「資料與備份」讀這張表。
# 表還不存在（新的 migration 還沒套用）或寫入失敗時只在 log 記一行，不影響備份本身。
log_db() {
	result="$1"
	name="$2"
	mysql -h "$DB_HOST" -u root "$DB_NAME" -e "INSERT INTO backup_log (happened_at, kind, result, file_name) VALUES ('$(date '+%F %T')', 'BACKUP', '$result', $name)" 2>/dev/null \
		|| echo "$(date '+%F %T') 備份紀錄沒有寫進資料庫（backup_log 表可能還沒建立）" >&2
}

# 使用者資料的指紋：除了共用資料以外每張表的 CHECKSUM，再取 md5。查不到時回空字串（當成有變動，照樣備份）。
fingerprint() {
	tables=$(mysql -N -h "$DB_HOST" -u root -e "SELECT GROUP_CONCAT(table_name ORDER BY table_name) FROM information_schema.tables WHERE table_schema = '$DB_NAME' AND table_type = 'BASE TABLE' AND table_name NOT IN ($EXCLUDED)" 2>/dev/null)
	[ -n "$tables" ] && [ "$tables" != "NULL" ] || return 0
	mysql -N -h "$DB_HOST" -u root "$DB_NAME" -e "CHECKSUM TABLE $tables" 2>/dev/null | md5sum | cut -d' ' -f1
}

# 把加密的備份檔解成 SQL 印到 stdout（還原、演練、寫完後的檢查都用它）。密碼從 stdin 交給 gpg。
# --no-symkey-cache：不讓 gpg-agent 記住密碼，每次都要真的用密碼解。
decrypt() {
	printf '%s' "$BACKUP_PASSPHRASE" | gpg -q --batch --pinentry-mode loopback --no-symkey-cache \
		--passphrase-fd 0 --decrypt "$1" | gunzip
}

# mysqldump → gzip → gpg 加密寫到 $1；stdin 是資料，所以密碼改用 fd 3 交給 gpg。
encrypt_dump() {
	mysqldump -h "$DB_HOST" -u root --single-transaction --routines --triggers --set-gtid-purged=OFF \
			--default-character-set=utf8mb4 "$DB_NAME" | gzip \
		| gpg -q --batch --yes --pinentry-mode loopback --no-symkey-cache --passphrase-fd 3 \
			--symmetric --cipher-algo AES256 --output "$1" 3<<EOF
$BACKUP_PASSPHRASE
EOF
}

backup() {
	if [ -z "${BACKUP_PASSPHRASE:-}" ]; then
		echo "$(date '+%F %T') 沒有設定 BACKUP_PASSPHRASE（.env），不備份：不存沒加密的備份（spec 7.3-9）" >&2
		log_db FAILURE NULL
		return 1
	fi
	stamp=$(date +%Y%m%d-%H%M)
	file="$DIR/${DB_NAME}-${stamp}.sql.gz.gpg"
	# 試解一次：確認密碼解得開，而且 mysqldump 有跑完（完整的 dump 最後一行是「-- Dump completed」）
	if encrypt_dump "$file.tmp" && decrypt "$file.tmp" | tail -n 1 | grep -q '^-- Dump completed'; then
		mv "$file.tmp" "$file"
		echo "$(date '+%F %T') 備份完成：$file"
		log_db SUCCESS "'$(basename "$file")'"
	else
		rm -f "$file.tmp"
		echo "$(date '+%F %T') 備份失敗，5 分鐘後再試一次" >&2
		log_db FAILURE NULL
		return 1
	fi
	# 只留最近 KEEP 份（只刪這個資料庫的備份檔；加密以前的 .sql.gz 也算在內，會被新的加密備份慢慢擠掉）
	ls -1t "$DIR/${DB_NAME}-"*.sql.gz "$DIR/${DB_NAME}-"*.sql.gz.gpg 2>/dev/null | tail -n +"$((KEEP + 1))" | while read -r old; do rm -f "$old"; done
}

# 週一到週五、BACKUP_TIME 起 10 分鐘內、今天還沒檢查過
due() {
	now=$(date +%H%M | sed 's/^0*//')
	[ "$(date +%u)" -le 5 ] && [ "${now:-0}" -ge "$AT" ] && [ "${now:-0}" -lt "$((AT + 10))" ] \
		&& [ "$(cat "$CHECKED" 2>/dev/null)" != "$(date +%F)" ]
}

# 還原與演練用（docs/backup.md）：sh /tmp/backup.sh decrypt /backups/檔名.sql.gz.gpg → 印出解密後的 SQL
if [ "${1:-}" = "decrypt" ]; then
	decrypt "$2"
	exit
fi

mkdir -p "$DIR"
[ -n "${BACKUP_PASSPHRASE:-}" ] || echo "$(date '+%F %T') 警告：沒有設定 BACKUP_PASSPHRASE，到了備份時間也不會備份" >&2
while true; do
	if due; then
		current=$(fingerprint)
		if [ -n "$current" ] && [ "$current" = "$(cat "$FINGERPRINT" 2>/dev/null)" ]; then
			echo "$(date '+%F %T') 資料和上次備份時一樣，不備份"
			date +%F > "$CHECKED"
		elif backup; then
			[ -n "$current" ] && echo "$current" > "$FINGERPRINT"
			date +%F > "$CHECKED"
		else
			sleep 240
		fi
	fi
	sleep 60
done

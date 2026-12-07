#!/bin/sh
# 展示帳號每天還原（spec 7.3-5、DR-082）：在雲端的 demo-reset 容器裡執行（和資料庫同一個 mysql:8.4 映像檔，不另裝套件）。
# - sh demo-reset.sh snapshot：把展示帳號「現在的資料」存成快照（只有展示帳號自己的列，不含共用資料與其他帳號）。
# - sh demo-reset.sh restore ：在一個資料庫交易裡刪掉展示帳號的資料、倒回快照、解除登入鎖定，最後才 COMMIT。
#   還原到一半訪客讀到的是舊資料；剛好在還原時存檔的請求會等交易結束才寫入，之後下一次還原會清掉。
#   任何一步失敗都不 COMMIT，連線結束時自動 rollback，展示帳號維持原樣。
# - 沒有參數（容器的預設模式）：每天 DEMO_TIME（預設 0400，台灣時間）起 10 分鐘內還原一次，週末也做。
# 這是「交易與資金異動不硬刪除」規則唯一的例外：只刪展示帳號自己的假資料（DR-082）。
# 密碼從環境變數 MYSQL_PWD 讀（docker-compose.prod.yml 由 .env 帶入），不寫在這裡，也不放在指令參數裡。
set -u
DB_HOST="${DB_HOST:-db}"
DB_NAME="${DB_NAME:-stock_manager}"
# 去掉開頭的 0（0400 → 400），不然 $((...)) 會把 0 開頭的數字當成八進位
AT=$(echo "${DEMO_TIME:-0400}" | sed 's/^0*//')
SNAPSHOT="${SNAPSHOT:-/demo/demo-snapshot.sql}"
RESTORED="$(dirname "$SNAPSHOT")/.restored"
# 有 user_id 的個人資料表（不含 backup_log：那是系統紀錄）。還原時暫時關掉外鍵檢查，所以順序只影響可讀性。
TABLES="cash_account loan recurring_item rate_setting trade trade_revision pledge_collateral source_allocation cash_movement cash_movement_revision split_alert_dismissal auto_split_record"

log() {
	echo "$(date '+%F %T') $*"
}

# 印出展示帳號的 id；帳號名稱有奇怪字元、找不到、或不是一般使用者（USER）就拒絕，回傳 1。
# 帳號名稱會放進 SQL 字串，所以先限制只能是英數字和 _ - .，避免被注入。
demo_id() {
	case "${DEMO_USERNAME:-}" in
		"" | *[!A-Za-z0-9_.-]*)
			log "DEMO_USERNAME 是空的或含有英數字、_、-、. 以外的字元，不執行" >&2
			return 1
			;;
	esac
	row=$(mysql -N -h "$DB_HOST" -u root "$DB_NAME" -e "SELECT id, role FROM app_user WHERE username = '$DEMO_USERNAME'") || return 1
	set -- $row
	if [ -z "${1:-}" ]; then
		log "找不到帳號 $DEMO_USERNAME，請先由管理者建立（docs/demo.md）" >&2
		return 1
	fi
	if [ "${2:-}" != "USER" ]; then
		log "帳號 $DEMO_USERNAME 不是一般使用者（$2），不能當展示帳號" >&2
		return 1
	fi
	echo "$1"
}

snapshot() {
	id=$(demo_id) || return 1
	mkdir -p "$(dirname "$SNAPSHOT")"
	# --no-create-info：只要資料列，不重建表；--where 每張表都只取展示帳號的列
	# --skip-add-locks、--skip-disable-keys：不產生 LOCK TABLES／ALTER TABLE，還原時才能包在同一個交易裡
	# shellcheck disable=SC2086
	if mysqldump -h "$DB_HOST" -u root --no-create-info --skip-triggers --skip-add-locks --skip-disable-keys \
			--complete-insert --single-transaction --set-gtid-purged=OFF --default-character-set=utf8mb4 \
			--where="user_id=$id" "$DB_NAME" $TABLES > "$SNAPSHOT.tmp" \
		&& tail -n 1 "$SNAPSHOT.tmp" | grep -q '^-- Dump completed'; then
		mv "$SNAPSHOT.tmp" "$SNAPSHOT"
		log "快照完成：$SNAPSHOT（帳號 $DEMO_USERNAME，id $id）"
	else
		rm -f "$SNAPSHOT.tmp"
		log "快照失敗，舊的快照（如果有）維持不變" >&2
		return 1
	fi
}

restore() {
	if [ ! -f "$SNAPSHOT" ]; then
		log "還沒有快照（$SNAPSHOT），不還原。做法見 docs/demo.md"
		return 0
	fi
	id=$(demo_id) || return 1
	# 整段 SQL 一次交給 mysql：中途任何一句失敗，mysql 會停下來並回傳失敗，交易沒有 COMMIT，連線一斷就 rollback。
	# 快照裡不可以有自己的 COMMIT 或 autocommit 設定，不然會提早寫進去；保險起見過濾掉（mysqldump 預設不會產生）。
	{
		echo "SET FOREIGN_KEY_CHECKS=0;"
		echo "START TRANSACTION;"
		for t in $TABLES; do
			echo "DELETE FROM $t WHERE user_id = $id;"
		done
		grep -v -i -E '^[[:space:]]*(COMMIT|SET[[:space:]]+autocommit)' "$SNAPSHOT"
		echo "UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE id = $id;"
		echo "COMMIT;"
	} | mysql -h "$DB_HOST" -u root --default-character-set=utf8mb4 "$DB_NAME"
	if [ $? -eq 0 ]; then
		log "還原完成：帳號 $DEMO_USERNAME 回到快照的樣子"
	else
		log "還原失敗，展示帳號維持原樣" >&2
		return 1
	fi
}

# 每天 DEMO_TIME 起 10 分鐘內、今天還沒還原過
due() {
	now=$(date +%H%M | sed 's/^0*//')
	[ "${now:-0}" -ge "${AT:-0}" ] && [ "${now:-0}" -lt "$((${AT:-0} + 10))" ] \
		&& [ "$(cat "$RESTORED" 2>/dev/null)" != "$(date +%F)" ]
}

case "${1:-}" in
	snapshot) snapshot; exit ;;
	restore) restore; exit ;;
	"") ;;
	*) echo "用法：sh demo-reset.sh [snapshot|restore]" >&2; exit 2 ;;
esac

if [ -z "${DEMO_USERNAME:-}" ]; then
	log "沒有設定 DEMO_USERNAME，不做每日還原"
	while true; do sleep 3600; done
fi
mkdir -p "$(dirname "$SNAPSHOT")"
log "每天 ${DEMO_TIME:-0400} 還原展示帳號 $DEMO_USERNAME"
while true; do
	if due; then
		if restore; then
			date +%F > "$RESTORED"
		else
			sleep 240
		fi
	fi
	sleep 60
done

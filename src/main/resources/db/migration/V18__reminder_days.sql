-- 提醒天數改成個人設定（spec v1.36 4.5-5，DR-087）。
-- 個人費率：全域預設列在這裡寫入，使用者在設定頁新增自己的版本。這四種不綁借款，ck_rate_setting_loan 不用改。
INSERT INTO rate_setting (user_id, kind, value, effective_date, note, created_at) VALUES
(NULL, 'LOAN_DUE_REMINDER_DAYS',  30,  '2000-01-01', '預設：借款到期前 30 天開始提醒',             '2026-12-16 00:00:00'),
(NULL, 'RECONCILE_REMINDER_DAYS', 30,  '2000-01-01', '預設：超過 30 天沒對帳就提醒',               '2026-12-16 00:00:00'),
(NULL, 'DIVIDEND_REMINDER_DAYS',  180, '2000-01-01', '預設：除息後 180 天內還沒記配息就提醒',       '2026-12-16 00:00:00'),
(NULL, 'BACKUP_REMINDER_DAYS',    365, '2000-01-01', '預設：超過 365 天沒匯出或演練還原就提醒',     '2026-12-16 00:00:00');

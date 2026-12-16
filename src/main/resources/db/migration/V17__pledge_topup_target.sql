-- 追繳估算的補繳目標與質押預設門檻（spec v1.35，DR-084、DR-086）。
-- 1. 每筆質押的補繳目標 MAINTENANCE_TOPUP 和提醒線、追繳線一樣綁借款（loan_id 必填）。
ALTER TABLE rate_setting DROP CHECK ck_rate_setting_loan;
ALTER TABLE rate_setting ADD CONSTRAINT ck_rate_setting_loan CHECK (
    (kind IN ('LOAN_ANNUAL_RATE', 'MAINTENANCE_WARN', 'MAINTENANCE_CALL', 'MAINTENANCE_TOPUP', 'LOAN_MONTHLY_PAYMENT'))
        = (loan_id IS NOT NULL)
    AND (loan_id IS NULL OR user_id IS NOT NULL));

-- 2. 新增質押時的預設提醒線、追繳線、補繳目標：個人費率，全域預設列在這裡寫入，使用者在設定頁新增自己的版本。
--    166%：大部分券商的不限用途借貸，整戶低於 130% 追繳、補回 166% 以上才解除（2026-12-15 查證）。
INSERT INTO rate_setting (user_id, kind, value, effective_date, note, created_at) VALUES
(NULL, 'PLEDGE_WARN_DEFAULT',  1.50, '2000-01-01', '預設：新增質押的提醒線 150%',                          '2026-12-15 00:00:00'),
(NULL, 'PLEDGE_CALL_DEFAULT',  1.30, '2000-01-01', '預設：新增質押的追繳線 130%',                          '2026-12-15 00:00:00'),
(NULL, 'PLEDGE_TOPUP_DEFAULT', 1.66, '2000-01-01', '預設：補繳目標 166%（大部分券商補回 166% 才解除追繳）', '2026-12-15 00:00:00');

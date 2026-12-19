-- 借款年利率上限改成個人設定（DR-097，使用者 2026-12-17 同意）：輸入年利率時擋打錯字的上限，預設 30%。
-- 個人費率、不綁借款，ck_rate_setting_loan 不用改。
INSERT INTO rate_setting (user_id, kind, value, effective_date, note, created_at) VALUES
(NULL, 'LOAN_RATE_MAX', 0.30, '2000-01-01', '預設：借款年利率最高 30%（擋打錯字）', '2026-12-17 00:00:00');

-- 反分割與減資（spec 4.2-10、4.2-11、DR-105，2026-12-19）。
-- trade.type 加 REVERSE_SPLIT、CAPITAL_REDUCTION：
--   REVERSE_SPLIT：shares 是減少的股數，金額 0、沒有帳戶、價格、手續費、證交稅（和分割同一個形狀）。
--   CAPITAL_REDUCTION：shares 是減少的股數，price 是每股退還現金（可為 0），amount 是退款（元以下捨去，可為 0），
--                      退款大於 0 才有帳戶；沒有手續費、證交稅。
ALTER TABLE trade DROP CHECK ck_trade_type;
ALTER TABLE trade
    ADD CONSTRAINT ck_trade_type CHECK (type IN ('OPENING', 'BUY', 'SELL', 'STOCK_DIVIDEND', 'SPLIT', 'REVERSE_SPLIT',
        'CAPITAL_REDUCTION'));

ALTER TABLE trade DROP CHECK ck_trade_shape;
ALTER TABLE trade
    ADD CONSTRAINT ck_trade_shape CHECK (
        (type = 'OPENING' AND account_id IS NULL AND price IS NULL AND fee IS NULL AND tax IS NULL AND amount > 0)
        OR (type = 'BUY' AND account_id IS NOT NULL AND price IS NOT NULL AND fee IS NOT NULL AND tax IS NULL
            AND amount > 0)
        OR (type = 'SELL' AND account_id IS NOT NULL AND price IS NOT NULL AND fee IS NOT NULL AND tax IS NOT NULL
            AND amount > 0)
        OR (type IN ('STOCK_DIVIDEND', 'SPLIT', 'REVERSE_SPLIT') AND account_id IS NULL AND price IS NULL
            AND fee IS NULL AND tax IS NULL AND amount = 0)
        OR (type = 'CAPITAL_REDUCTION' AND price IS NOT NULL AND price >= 0 AND fee IS NULL AND tax IS NULL
            AND amount >= 0 AND (amount > 0) = (account_id IS NOT NULL)));

-- 原本價格要大於 0（V10）；減資的 price 是每股退還現金，彌補虧損的減資是 0。
ALTER TABLE trade DROP CHECK ck_trade_amounts;
ALTER TABLE trade
    ADD CONSTRAINT ck_trade_amounts CHECK (
        shares > 0
        AND (price IS NULL OR price > 0 OR (type = 'CAPITAL_REDUCTION' AND price = 0))
        AND (fee IS NULL OR (fee >= 0 AND fee = TRUNCATE(fee, 0)))
        AND (tax IS NULL OR (tax >= 0 AND tax = TRUNCATE(tax, 0)))
        AND amount = TRUNCATE(amount, 0));

-- 現金異動加「減資退款」：和買進、賣出股票一樣由交易自動記、一定屬於某筆交易。
ALTER TABLE cash_movement DROP CHECK ck_cash_movement_type;
ALTER TABLE cash_movement DROP CHECK ck_cash_movement_stock;
ALTER TABLE cash_movement
    ADD CONSTRAINT ck_cash_movement_type CHECK (type IN ('OPENING', 'DEPOSIT', 'WITHDRAWAL', 'TRANSFER', 'RECONCILE',
        'LOAN_DISBURSEMENT', 'LOAN_PRINCIPAL', 'LOAN_INTEREST', 'LOAN_FEE', 'STOCK_BUY', 'STOCK_SELL', 'STOCK_REDUCTION',
        'DIVIDEND')),
    ADD CONSTRAINT ck_cash_movement_stock CHECK (
        (type IN ('STOCK_BUY', 'STOCK_SELL', 'STOCK_REDUCTION')) = (trade_id IS NOT NULL)
        AND (type = 'DIVIDEND') = (stock_id IS NOT NULL)
        AND (nhi_amount IS NULL OR (type = 'DIVIDEND' AND nhi_amount >= 0 AND nhi_amount = TRUNCATE(nhi_amount, 0))));

-- 使用者按「我已處理」的減資提醒（4.2-11）：同一個使用者同一筆官方減資事件只有一筆。
CREATE TABLE reduction_alert_dismissal (
    id         BIGINT   NOT NULL AUTO_INCREMENT,
    user_id    BIGINT   NOT NULL,
    event_id   BIGINT   NOT NULL,
    created_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_reduction_dismissal_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_reduction_dismissal_event FOREIGN KEY (event_id) REFERENCES price_adjustment_event (id),
    CONSTRAINT uk_reduction_dismissal UNIQUE (user_id, event_id)
);

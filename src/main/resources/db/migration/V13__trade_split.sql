-- 股票分割（DR-058，2026-11-19）：trade.type 加 SPLIT。
-- shares 是分割增加的股數（分割日持股 × (比例 − 1)），amount 0、沒有帳戶、價格、手續費、證交稅（和配股同一個形狀）；總成本不變。
ALTER TABLE trade DROP CHECK ck_trade_type;
ALTER TABLE trade
    ADD CONSTRAINT ck_trade_type CHECK (type IN ('OPENING', 'BUY', 'SELL', 'STOCK_DIVIDEND', 'SPLIT'));

ALTER TABLE trade DROP CHECK ck_trade_shape;
ALTER TABLE trade
    ADD CONSTRAINT ck_trade_shape CHECK (
        (type = 'OPENING' AND account_id IS NULL AND price IS NULL AND fee IS NULL AND tax IS NULL AND amount > 0)
        OR (type = 'BUY' AND account_id IS NOT NULL AND price IS NOT NULL AND fee IS NOT NULL AND tax IS NULL
            AND amount > 0)
        OR (type = 'SELL' AND account_id IS NOT NULL AND price IS NOT NULL AND fee IS NOT NULL AND tax IS NOT NULL
            AND amount > 0)
        OR (type IN ('STOCK_DIVIDEND', 'SPLIT') AND account_id IS NULL AND price IS NULL AND fee IS NULL AND tax IS NULL
            AND amount = 0));

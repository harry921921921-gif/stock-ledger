-- 用實際金額取代系統算的數字（DR-092 第 2 階段）：買進、賣出的手續費、證交稅照什麼改成實際金額。
-- NULL＝還沒對過（照系統算的）。和 cash_movement.actual_basis（V19）同一組代碼。
ALTER TABLE trade
    ADD COLUMN actual_basis VARCHAR(20) NULL,
    ADD CONSTRAINT ck_trade_actual_basis
        CHECK (actual_basis IS NULL OR (type IN ('BUY', 'SELL')
            AND actual_basis IN ('PASSBOOK', 'STATEMENT', 'BANK_NOTICE', 'OTHER')));

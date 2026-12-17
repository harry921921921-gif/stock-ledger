-- 用實際金額取代系統算的數字（DR-092）：記帳數字照什麼改成實際金額。NULL＝還沒對過（照系統算的）。
-- 第 1 階段只有配息用到；之後的階段（借款利息、固定收支）沿用同一個欄位。
ALTER TABLE cash_movement
    ADD COLUMN actual_basis VARCHAR(20) NULL,
    ADD CONSTRAINT ck_cash_movement_actual_basis
        CHECK (actual_basis IS NULL OR actual_basis IN ('PASSBOOK', 'STATEMENT', 'BANK_NOTICE', 'OTHER'));

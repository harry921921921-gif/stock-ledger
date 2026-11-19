-- 支援上櫃股票（spec v1.11、DR-049；2026-11-19 實作）：stock 加市場欄位，既有資料都是證交所（上市）。
-- 代號在上市、上櫃之間不會重複，uk_stock_code 維持代號唯一；萬一兩邊出現同一個代號，以先寫入的市場為準（程式不覆蓋）。
ALTER TABLE stock ADD COLUMN market VARCHAR(10) NOT NULL DEFAULT 'TWSE' AFTER kind;
ALTER TABLE stock ADD CONSTRAINT ck_stock_market CHECK (market IN ('TWSE', 'TPEX'));

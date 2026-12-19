-- 普通股每股面額（DR-097）：共用資料，排程從公開資訊觀測站股利分派公告的「普通股每股面額」抓。
-- 二代健保補充保費的股票股利照實際面額算；NULL＝還沒抓到（ETF 或還沒公告過），照一般的每股 10 元。
ALTER TABLE stock ADD COLUMN par_value DECIMAL(12,4) NULL;
ALTER TABLE stock ADD CONSTRAINT ck_stock_par_value CHECK (par_value IS NULL OR par_value > 0);

-- 配息資料補齊（DR-093）：現金股利（收益分配）發放日。股票來自公開資訊觀測站股利分派公告，
-- 上市 ETF 來自證交所 ETF e添富配息清單，上櫃 ETF 來自櫃買 ETF 訊息中心。對不到就是 NULL，不推估。
ALTER TABLE dividend
    ADD COLUMN pay_date DATE NULL;

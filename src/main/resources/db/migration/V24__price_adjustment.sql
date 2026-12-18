-- 報酬計算機的歷史價格調整事件（spec 5.7、7.1-8、DR-101、DR-102）：共用資料（沒有 user_id），由程式從證交所、櫃買中心抓。
-- 只存「事件前收盤」與「恢復買賣參考價」：含息總報酬乘上 前收盤 ÷ 參考價，除權息、分割、反分割、面額變更、減資都用這一條。
-- 同一檔同一天可能有兩種事件（例如同日除息又恢復買賣），所以唯一鍵含 kind。
CREATE TABLE price_adjustment_event (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    stock_id    BIGINT        NOT NULL,
    event_date  DATE          NOT NULL,
    kind        VARCHAR(20)   NOT NULL,
    pre_close   DECIMAL(12,4) NOT NULL,
    ref_price   DECIMAL(12,4) NOT NULL,
    source      VARCHAR(20)   NOT NULL,
    fetched_at  DATETIME      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_adjustment_stock FOREIGN KEY (stock_id) REFERENCES stock (id),
    CONSTRAINT uk_price_adjustment UNIQUE (stock_id, event_date, kind),
    CONSTRAINT ck_price_adjustment_prices CHECK (pre_close > 0 AND ref_price > 0),
    CONSTRAINT ck_price_adjustment_kind CHECK (kind IN ('EX_RIGHT', 'SPLIT', 'REVERSE_SPLIT', 'PAR_CHANGE', 'REDUCTION')),
    CONSTRAINT ck_price_adjustment_source CHECK (source IN ('TWSE_EX_RIGHT', 'TWSE_ETF_SPLIT', 'TWSE_PAR',
        'TWSE_REDUCTION', 'TPEX_EX_RIGHT', 'TPEX_ETF_SPLIT', 'TPEX_REDUCTION'))
);

-- 每個來源每一年抓到哪一天：準備到一半關機，下次只補沒完成的年份（7.1-8）。
CREATE TABLE price_adjustment_fetch (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    source           VARCHAR(20)  NOT NULL,
    year             INT          NOT NULL,
    fetched_through  DATE         NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_adjustment_fetch UNIQUE (source, year),
    CONSTRAINT ck_price_adjustment_fetch_source CHECK (source IN ('TWSE_EX_RIGHT', 'TWSE_ETF_SPLIT', 'TWSE_PAR',
        'TWSE_REDUCTION', 'TPEX_EX_RIGHT', 'TPEX_ETF_SPLIT', 'TPEX_REDUCTION'))
);

-- 成立後第一個有成交的日子（共用）：由個股日成交資訊找到後存，之後不用再找。NULL＝還沒找過。
ALTER TABLE stock ADD COLUMN first_trade_date DATE NULL;

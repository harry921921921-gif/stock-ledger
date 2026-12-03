-- 股票分割自動記錄（spec 4.2-9、7.1-7、DR-072，2026-11-25）。

-- 分割與面額變更公告：共用資料（沒有 user_id），由排程從證交所、櫃買中心抓。
-- ratio 是「分割後股數 ÷ 分割前股數」（公告的定義；反分割小於 1，面額變更可能不是整數，例如 2.5）。
-- ratio_from_prices：比例是用「停止前收盤 ÷ 恢復買賣參考價」算的（只有參考價表、沒抓到預告表時）。
CREATE TABLE stock_split_announcement (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    stock_id          BIGINT        NOT NULL,
    halt_date         DATE          NULL,
    resume_date       DATE          NOT NULL,
    kind              VARCHAR(20)   NOT NULL,
    ratio             DECIMAL(19,8) NOT NULL,
    ratio_from_prices BOOLEAN       NOT NULL,
    source            VARCHAR(20)   NOT NULL,
    fetched_at        DATETIME      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_split_announcement_stock FOREIGN KEY (stock_id) REFERENCES stock (id),
    CONSTRAINT uk_split_announcement UNIQUE (stock_id, resume_date),
    CONSTRAINT ck_split_announcement_kind CHECK (kind IN ('SPLIT', 'REVERSE_SPLIT', 'PAR_CHANGE')),
    CONSTRAINT ck_split_announcement_source CHECK (source IN ('TWSE_ETF', 'TWSE_PAR', 'TPEX_ETF')),
    CONSTRAINT ck_split_announcement_ratio CHECK (ratio > 0),
    INDEX idx_split_announcement_resume (resume_date)
);

-- 每個使用者對每筆公告處理過的結果：只處理一次，作廢自動記的分割後不會再記。
CREATE TABLE auto_split_record (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    announcement_id BIGINT       NOT NULL,
    outcome         VARCHAR(20)  NOT NULL,
    trade_id        BIGINT       NULL,
    message         VARCHAR(200) NULL,
    created_at      DATETIME     NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_auto_split_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_auto_split_announcement FOREIGN KEY (announcement_id) REFERENCES stock_split_announcement (id),
    CONSTRAINT fk_auto_split_trade FOREIGN KEY (trade_id, user_id) REFERENCES trade (id, user_id),
    CONSTRAINT uk_auto_split_user_announcement UNIQUE (user_id, announcement_id),
    CONSTRAINT ck_auto_split_outcome CHECK (outcome IN ('RECORDED', 'NOT_HELD', 'ALREADY_RECORDED', 'NEEDS_USER')),
    -- 要寫 IS NOT NULL：CHECK 遇到 NULL 會當成通過
    CONSTRAINT ck_auto_split_trade CHECK ((outcome = 'RECORDED') = (trade_id IS NOT NULL))
);

-- 使用者按「不是分割」關掉的跌幅提醒。
CREATE TABLE split_alert_dismissal (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    user_id    BIGINT NOT NULL,
    stock_id   BIGINT NOT NULL,
    trade_date DATE   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_split_dismissal_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_split_dismissal_stock FOREIGN KEY (stock_id) REFERENCES stock (id),
    CONSTRAINT uk_split_dismissal UNIQUE (user_id, stock_id, trade_date)
);

-- 跌幅提醒門檻：一天跌 30% 以上（台股一天最多跌 10%，正常交易不會發生）。系統門檻，所有人共用。
INSERT INTO rate_setting (user_id, kind, value, effective_date, note, created_at) VALUES
(NULL, 'SPLIT_ALERT_DROP', 0.30, '2026-11-26', '一天跌 30% 以上提醒可能是分割（DR-072）', '2026-11-25 00:00:00');

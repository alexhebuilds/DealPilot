CREATE TABLE IF NOT EXISTS campaign_stock_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    voucher_id BIGINT NOT NULL,
    operator_id BIGINT NOT NULL,
    notes VARCHAR(500) NOT NULL,
    db_stock INT NOT NULL,
    redis_stock VARCHAR(32),
    result VARCHAR(32) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_campaign_review (voucher_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

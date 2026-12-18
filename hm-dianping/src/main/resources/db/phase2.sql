CREATE TABLE merchant_shop (
  user_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL,
  PRIMARY KEY(user_id, shop_id)
) ENGINE=InnoDB;

CREATE TABLE marketing_campaign (
  voucher_id BIGINT NOT NULL PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  version INT NOT NULL DEFAULT 1,
  published_at DATETIME NULL,
  initialized INT NOT NULL DEFAULT 0,
  INDEX idx_campaign_shop(shop_id, status)
) ENGINE=InnoDB;

CREATE TABLE voucher_rule (
  voucher_id BIGINT NOT NULL PRIMARY KEY,
  version INT NOT NULL DEFAULT 1,
  valid_from DATE NOT NULL,
  valid_to DATE NOT NULL,
  weekdays VARCHAR(7) NOT NULL,
  min_spend BIGINT NOT NULL,
  stackable BOOLEAN NOT NULL DEFAULT FALSE,
  rule_text VARCHAR(512) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE campaign_outbox (
  event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  voucher_id BIGINT NOT NULL,
  version INT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  retry_count INT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_event(voucher_id,version),
  INDEX idx_pending(status,event_id)
) ENGINE=InnoDB;

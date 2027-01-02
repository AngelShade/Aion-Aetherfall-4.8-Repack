CREATE TABLE IF NOT EXISTS bdo_enhance_state (
 account_id INT NOT NULL PRIMARY KEY,
 failstack INT NOT NULL DEFAULT 0,
 cron_enabled TINYINT NOT NULL DEFAULT 0,
 updated_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS bdo_enhance_valks (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 account_id INT NOT NULL,
 stacks INT NOT NULL,
 label VARCHAR(64) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL,
 INDEX idx_bdo_valks_acc (account_id, created_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS bdo_enhance_pity (
 item_unique_id INT NOT NULL PRIMARY KEY,
 pity INT NOT NULL DEFAULT 0,
 updated_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS bdo_enhance_log (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 account_id INT NOT NULL,
 player_id INT NOT NULL,
 item_unique_id INT NOT NULL,
 item_id INT NOT NULL,
 mode VARCHAR(12) NOT NULL,
 from_level INT NOT NULL,
 to_level INT NOT NULL,
 outcome VARCHAR(20) NOT NULL,
 failstack_used INT NOT NULL,
 chance_bp INT NOT NULL,
 cron_used TINYINT NOT NULL DEFAULT 0,
 cron_kinah BIGINT NOT NULL DEFAULT 0,
 created_at BIGINT NOT NULL,
 INDEX idx_bdo_log_acc (account_id, created_at)
) ENGINE=InnoDB;

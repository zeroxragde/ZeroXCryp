CREATE DATABASE IF NOT EXISTS zeroxcryp
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

USE zeroxcryp;

CREATE TABLE IF NOT EXISTS users (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  name VARCHAR(120) NOT NULL,
  email VARCHAR(254) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  vault_salt CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  vault_check_ciphertext VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  vault_check_nonce VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  vault_key_wrapped TEXT NULL,
  vault_key_wrap_nonce VARCHAR(64) NULL,
  session_days INT NOT NULL DEFAULT 1,
  session_days_configured TINYINT(1) NOT NULL DEFAULT 0,
  failed_login_attempts INT NOT NULL DEFAULT 0,
  locked_at DATETIME NULL,
  reset_code_hash VARCHAR(128) NULL,
  reset_code_expires_at DATETIME NULL,
  reset_code_attempts INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_users_email (email)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS api_tokens (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  label VARCHAR(80) NOT NULL,
  token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  expires_at TIMESTAMP(3) NOT NULL,
  last_used_at TIMESTAMP(3) NULL DEFAULT NULL,
  revoked_at TIMESTAMP(3) NULL DEFAULT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_api_tokens_hash (token_hash),
  KEY ix_api_tokens_user_active (user_id, revoked_at, expires_at),
  CONSTRAINT fk_api_tokens_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS vault_items (
  id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  item_type ENUM('note', 'access') NOT NULL,
  ciphertext MEDIUMTEXT NOT NULL,
  nonce VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  card_color VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '#2563EB',
  sort_order INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY ix_vault_items_owner_updated (user_id, updated_at),
  KEY ix_vault_items_owner_sort (user_id, item_type, sort_order),
  CONSTRAINT fk_vault_items_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- !Ups

-- Server-side sessions, the cookie carries a random token and only its SHA-256 hash is stored here.
CREATE TABLE sessions (
  id UUID NOT NULL,
  user_id UUID NOT NULL,
  token_hash TEXT NOT NULL,
  started_at TIMESTAMPTZ NOT NULL,
  expires_on TIMESTAMPTZ NOT NULL,
  last_seen_at TIMESTAMPTZ NOT NULL,
  CONSTRAINT sessions_id_pk PRIMARY KEY (id),
  CONSTRAINT sessions_token_hash_unique UNIQUE (token_hash),
  CONSTRAINT sessions_users_fk FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE
);

CREATE INDEX sessions_user_id_index ON sessions USING BTREE (user_id);
CREATE INDEX sessions_expires_on_index ON sessions USING BTREE (expires_on);

-- The session version mechanism is replaced by the sessions table, cookies issued before this change stop working
ALTER TABLE users DROP COLUMN session_version;

-- P-04 (M2): 로그인 세션. refresh token은 SHA-256 해시만 저장한다.
-- 운영 데이터(update_synch=false). baseline-core 패키지의 sys_db_object/sys_dictionary와 함께 변경한다.

CREATE TABLE "sys_user_session" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "refresh_hash" varchar(64) NOT NULL,
  "previous_hash" varchar(64),
  "issued_on" timestamptz NOT NULL,
  "expires_on" timestamptz NOT NULL,
  "last_used_on" timestamptz,
  "revoked_on" timestamptz,
  "revoked_reason" varchar(40),
  "client_ip" varchar(45),
  "user_agent" varchar(255),
  CONSTRAINT "sys_user_session_refresh_hash_uk" UNIQUE ("refresh_hash")
);
CREATE INDEX "sys_user_session_user_idx" ON "sys_user_session" ("user");
-- 회전 직전 refresh token 재사용 감지용
CREATE INDEX "sys_user_session_previous_hash_idx" ON "sys_user_session" ("previous_hash");

-- 잠금 시각: vulnops.security.login.lockout_minutes 경과 후 자동 해제 (0이면 관리자 해제)
ALTER TABLE "sys_user" ADD COLUMN "locked_on" timestamptz;

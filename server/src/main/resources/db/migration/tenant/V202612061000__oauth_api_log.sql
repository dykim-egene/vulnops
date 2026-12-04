-- P-10 §5 (M7.2): OAuth Client Credentials, 호출 로그.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- 운영 데이터 (update_synch=false): 환경마다 따로 발급하므로 Update Set 캡처 대상이 아니다.

CREATE TABLE "sys_oauth_client" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "client_id" varchar(128) NOT NULL,
  -- internal_type=password: Argon2id 해시, 조회·감사에 노출되지 않는다
  "secret_hash" varchar(255),
  "user" uuid NOT NULL,
  "token_ttl" integer DEFAULT 1800 NOT NULL,
  "allowed_ips" varchar(1000),
  "rate_limit_per_minute" integer,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  "secret_issued_on" timestamptz,
  "last_used_on" timestamptz,
  CONSTRAINT "sys_oauth_client_client_id_uk" UNIQUE ("client_id")
);
CREATE INDEX "sys_oauth_client_user_idx" ON "sys_oauth_client" ("user");

-- 쓰기는 ApiLogWriter(별도 트랜잭션)만. 본문·헤더·쿼리스트링은 저장하지 않는다 (security.md)
CREATE TABLE "sys_api_log" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "client" uuid,
  "client_id_text" varchar(128),
  "user" uuid,
  "api_type" varchar(20) NOT NULL,
  "method" varchar(10) NOT NULL,
  "path" varchar(1024) NOT NULL,
  "status" integer NOT NULL,
  "duration_ms" integer NOT NULL,
  "client_ip" varchar(45),
  "request_id" varchar(36)
);
CREATE INDEX "sys_api_log_created_idx" ON "sys_api_log" ("sys_created_on");
CREATE INDEX "sys_api_log_client_idx" ON "sys_api_log" ("client");

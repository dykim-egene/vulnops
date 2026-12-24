-- P-17 §A (M9): 시스템 로그. syslog에 요청 ID, 로그인 기록 테이블.
--
-- sys_login_log: 운영 로그 (update_synch=false, no_audit=true). 쓰기는 LoginLogWriter만.

-- 요청 ID 또는 job:{sys_job.sys_id}. 이전 기록은 비어 있다
ALTER TABLE "syslog" ADD COLUMN "request_id" varchar(64);
CREATE INDEX "syslog_request_id_idx" ON "syslog" ("request_id");

-- 같은 요청의 기록을 찾는다
CREATE INDEX "sys_api_log_request_id_idx" ON "sys_api_log" ("request_id");

CREATE TABLE "sys_login_log" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid,
  "event" varchar(20) NOT NULL,
  "reason" varchar(20),
  "client_ip" varchar(45),
  "user_agent" varchar(255),
  "request_id" varchar(64)
);
CREATE INDEX "sys_login_log_created_on_idx" ON "sys_login_log" ("sys_created_on");
CREATE INDEX "sys_login_log_user_idx" ON "sys_login_log" ("user");
CREATE INDEX "sys_login_log_request_id_idx" ON "sys_login_log" ("request_id");

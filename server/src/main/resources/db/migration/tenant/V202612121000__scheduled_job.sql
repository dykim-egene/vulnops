-- P-12 §A.5·A.6 (M8.2): 예약 작업과 실행 기록. baseline-core 패키지의 딕셔너리와 함께 변경한다.

CREATE TABLE "sysauto_script" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sysauto_script_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  -- 다음 실행 시각은 여기 두지 않고 sys_job에 둔다 (이관할 때 섞이지 않도록)
  "schedule" varchar(20) DEFAULT 'daily' NOT NULL,
  "run_time" varchar(5),
  "days_of_week" varchar(20),
  "day_of_month" integer,
  "interval_minutes" integer,
  "run_at" timestamptz,
  "time_zone" varchar(40),
  -- 환경마다 sys_id가 다르므로 user_name으로 지정한다
  "run_as" varchar(100) NOT NULL,
  "timeout_seconds" integer DEFAULT 60 NOT NULL,
  "script" text
);
CREATE TRIGGER "sysauto_script_protect_delete" BEFORE DELETE ON "sysauto_script"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- 운영 데이터 (update_synch=false). 정의를 지워도 기록은 남는다
CREATE TABLE "sysauto_run" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "scheduled_job" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "job" uuid NOT NULL,
  "state" varchar(20) DEFAULT 'running' NOT NULL,
  "planned_at" timestamptz NOT NULL,
  "started_at" timestamptz NOT NULL,
  "finished_at" timestamptz,
  "run_as" varchar(100) NOT NULL,
  -- "지금 실행"을 누른 사용자 (예약 시각의 실행이면 비어 있다)
  "requested_by" varchar(100),
  "error" varchar(1000),
  "log" varchar(4000)
);
CREATE INDEX "sysauto_run_scheduled_job_idx" ON "sysauto_run" ("scheduled_job", "started_at");
CREATE INDEX "sysauto_run_created_idx" ON "sysauto_run" ("sys_created_on");
CREATE INDEX "sysauto_run_job_idx" ON "sysauto_run" ("job");
CREATE INDEX "sysauto_run_running_idx" ON "sysauto_run" ("job") WHERE "state" = 'running';

-- 예약마다 마지막 작업을 찾는다
CREATE INDEX "sys_job_group_last_idx" ON "sys_job" ("group_key", "sequence" DESC) WHERE "group_key" IS NOT NULL;

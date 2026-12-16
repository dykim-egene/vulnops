-- P-16 (M8.5a): 업무 시간표, 휴일 달력, SLA 정의(update_synch=true)와 측정 기록(엔진만 쓴다)

CREATE TABLE "sys_work_calendar" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_work_calendar_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  CONSTRAINT "sys_work_calendar_name_uk" UNIQUE ("name"),
  "description" varchar(1000),
  "time_zone" varchar(60),
  "hours" jsonb NOT NULL
);

CREATE TRIGGER "sys_work_calendar_protect_delete" BEFORE DELETE ON "sys_work_calendar"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_holiday_calendar" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_holiday_calendar_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  CONSTRAINT "sys_holiday_calendar_name_uk" UNIQUE ("name"),
  "description" varchar(1000)
);

CREATE TRIGGER "sys_holiday_calendar_protect_delete" BEFORE DELETE ON "sys_holiday_calendar"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_holiday" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_holiday_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "calendar" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "start_date" date NOT NULL,
  "end_date" date,
  "repeat_yearly" boolean DEFAULT false NOT NULL
);

CREATE TRIGGER "sys_holiday_protect_delete" BEFORE DELETE ON "sys_holiday"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_work_calendar_holidays" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_work_calendar_holidays_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "work_calendar" uuid NOT NULL,
  "holiday_calendar" uuid NOT NULL,
  CONSTRAINT "sys_work_calendar_holidays_uk" UNIQUE ("work_calendar", "holiday_calendar")
);

CREATE TRIGGER "sys_work_calendar_holidays_protect_delete" BEFORE DELETE ON "sys_work_calendar_holidays"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_sla" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_sla_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  CONSTRAINT "sys_sla_name_uk" UNIQUE ("name"),
  "description" varchar(1000),
  "table_name" varchar(80) NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "kind" varchar(20) DEFAULT 'resolution' NOT NULL,
  "start_condition" text NOT NULL,
  "pause_condition" text,
  "stop_condition" text NOT NULL,
  "on_start_unmatched" varchar(20) DEFAULT 'cancel' NOT NULL,
  "start_field" varchar(80),
  "target_type" varchar(20) DEFAULT 'duration' NOT NULL,
  "duration_minutes" integer,
  "target_field" varchar(80),
  "calendar" uuid,
  "thresholds" varchar(100)
);

CREATE TRIGGER "sys_sla_protect_delete" BEFORE DELETE ON "sys_sla"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_sla_record" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sla" uuid NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "document" uuid NOT NULL,
  "state" varchar(20) DEFAULT 'running' NOT NULL,
  "breached" boolean DEFAULT false NOT NULL,
  "started_at" timestamptz NOT NULL,
  "target_at" timestamptz,
  "paused_at" timestamptz,
  "pauses" jsonb,
  "paused_seconds" bigint DEFAULT 0 NOT NULL,
  "reached" integer DEFAULT 0 NOT NULL,
  "reached_at" timestamptz,
  "ended_at" timestamptz,
  "elapsed_seconds" bigint,
  "definition" jsonb NOT NULL,
  "revision" integer DEFAULT 0 NOT NULL
);

CREATE INDEX "sys_holiday_calendar_idx" ON "sys_holiday" ("calendar");
CREATE INDEX "sys_sla_record_document_idx" ON "sys_sla_record" ("document");
-- 한 레코드에 같은 정의의 진행 중 측정은 하나
CREATE UNIQUE INDEX "sys_sla_record_open_uk" ON "sys_sla_record" ("sla", "document")
  WHERE "state" IN ('running', 'paused');

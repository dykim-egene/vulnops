-- P-01 코어 테이블: Update Set·task
-- 테넌트 스키마(t_{key})마다 테넌트 DB 롤로 실행된다. search_path = 테넌트 스키마.
-- 이 파일의 테이블을 바꾸면 같은 PR에서 baseline-core 패키지의 sys_db_object/sys_dictionary도 갱신한다.

CREATE TABLE "sys_update_set" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "state" varchar(20) DEFAULT 'in_progress' NOT NULL,
  "application" uuid,
  "parent" uuid,
  "description" varchar(4000),
  "completed_on" timestamptz
);
CREATE INDEX "sys_update_set_application_idx" ON "sys_update_set" ("application");
CREATE INDEX "sys_update_set_parent_idx" ON "sys_update_set" ("parent");

CREATE TABLE "sys_update_entry" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "update_set" uuid NOT NULL,
  "name" varchar(250) NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "target_sys_id" uuid NOT NULL,
  "action" varchar(20) NOT NULL,
  "payload" jsonb,
  "base_mod_count" integer,
  "sequence" bigint NOT NULL
);
CREATE INDEX "sys_update_entry_update_set_name_idx" ON "sys_update_entry" ("update_set", "name");
CREATE INDEX "sys_update_entry_update_set_idx" ON "sys_update_entry" ("update_set");

CREATE TABLE "task" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_class_name" varchar(80) DEFAULT 'task' NOT NULL,
  "number" varchar(40),
  "state" integer DEFAULT 1 NOT NULL,
  "short_description" varchar(160) NOT NULL,
  "description" varchar(4000),
  "priority" integer DEFAULT 4 NOT NULL,
  "assigned_to" uuid,
  "assignment_group" uuid,
  "opened_by" uuid,
  "opened_at" timestamptz,
  "closed_at" timestamptz,
  "due_date" timestamptz,
  "active" boolean DEFAULT true NOT NULL,
  "approval" varchar(40) DEFAULT 'not_requested' NOT NULL,
  CONSTRAINT "task_number_uk" UNIQUE ("number")
);
CREATE INDEX "task_sys_class_name_idx" ON "task" ("sys_class_name");
CREATE INDEX "task_assigned_to_idx" ON "task" ("assigned_to");
CREATE INDEX "task_assignment_group_idx" ON "task" ("assignment_group");
CREATE INDEX "task_opened_by_idx" ON "task" ("opened_by");

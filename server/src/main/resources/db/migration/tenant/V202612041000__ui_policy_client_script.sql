-- P-08 (M5.2): 동적 폼 — UI Policy, Client Script, 전역 UI Script.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- 메타데이터 (update_synch=true): sys_ui_policy, sys_ui_policy_action, sys_client_script, sys_ui_script

CREATE TABLE "sys_ui_policy" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_policy_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "table" varchar(80) NOT NULL,
  "short_description" varchar(100) NOT NULL,
  "conditions" text,
  "view" uuid,
  "on_load" boolean DEFAULT true NOT NULL,
  "reverse_if_false" boolean DEFAULT true NOT NULL,
  "inherit" boolean DEFAULT false NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL
);
CREATE INDEX "sys_ui_policy_table_idx" ON "sys_ui_policy" ("table");
CREATE INDEX "sys_ui_policy_sys_scope_idx" ON "sys_ui_policy" ("sys_scope");

CREATE TABLE "sys_ui_policy_action" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_policy_action_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "ui_policy" uuid NOT NULL,
  "field" varchar(80) NOT NULL,
  "visible" varchar(10) DEFAULT 'leave' NOT NULL,
  "mandatory" varchar(10) DEFAULT 'leave' NOT NULL,
  "read_only" varchar(10) DEFAULT 'leave' NOT NULL,
  CONSTRAINT "sys_ui_policy_action_policy_field_uk" UNIQUE ("ui_policy", "field")
);

CREATE TABLE "sys_client_script" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_client_script_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "table" varchar(80) NOT NULL,
  "view" uuid,
  "type" varchar(20) DEFAULT 'onLoad' NOT NULL,
  "field" varchar(80),
  "order" integer DEFAULT 100 NOT NULL,
  "script" text,
  "inherit" boolean DEFAULT false NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000)
);
CREATE INDEX "sys_client_script_table_idx" ON "sys_client_script" ("table");
CREATE INDEX "sys_client_script_sys_scope_idx" ON "sys_client_script" ("sys_scope");

CREATE TABLE "sys_ui_script" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_script_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "script" text,
  "global" boolean DEFAULT false NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_ui_script_name_uk" UNIQUE ("name")
);

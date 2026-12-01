-- P-06 (M3): 스크립트 엔진 — Business Rule, Script Include, syslog.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- sys_script·sys_script_include: 메타데이터 (update_synch=true). syslog: 운영 로그 (update_synch=false, no_audit=true),
-- 쓰기는 SyslogWriter 내부 JDBC만 (레코드 엔진은 system 컨텍스트만 허용).

CREATE TABLE "sys_script" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_script_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "collection" varchar(80) NOT NULL,
  "when" varchar(20) DEFAULT 'before' NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "action_insert" boolean DEFAULT false NOT NULL,
  "action_update" boolean DEFAULT false NOT NULL,
  "action_delete" boolean DEFAULT false NOT NULL,
  "action_query" boolean DEFAULT false NOT NULL,
  "condition" text,
  "script" text,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000)
);
CREATE INDEX "sys_script_collection_idx" ON "sys_script" ("collection");
CREATE INDEX "sys_script_sys_scope_idx" ON "sys_script" ("sys_scope");

CREATE TABLE "sys_script_include" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_script_include_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "api_name" varchar(200) NOT NULL,
  "script" text,
  "client_callable" boolean DEFAULT false NOT NULL,
  "access" varchar(20) DEFAULT 'public' NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_script_include_api_name_uk" UNIQUE ("api_name")
);
CREATE INDEX "sys_script_include_sys_scope_idx" ON "sys_script_include" ("sys_scope");

CREATE TRIGGER "sys_script_protect_delete" BEFORE DELETE ON "sys_script"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_script_include_protect_delete" BEFORE DELETE ON "sys_script_include"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "syslog" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "level" varchar(10) NOT NULL,
  "source" varchar(200) NOT NULL,
  "source_table" varchar(80),
  "source_sys_id" uuid,
  "message" varchar
);
CREATE INDEX "syslog_created_on_idx" ON "syslog" ("sys_created_on");
CREATE INDEX "syslog_source_idx" ON "syslog" ("source_table", "source_sys_id");

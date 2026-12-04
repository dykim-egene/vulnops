-- P-10 (M7.1): Scripted REST — sys_ws_definition, sys_ws_operation.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- 메타데이터 (update_synch=true)

CREATE TABLE "sys_ws_definition" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ws_definition_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "api_id" varchar(80) NOT NULL,
  "default_version" varchar(10) DEFAULT 'v1' NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_ws_definition_scope_api_uk" UNIQUE ("sys_scope", "api_id")
);

CREATE TABLE "sys_ws_operation" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ws_operation_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "web_service_definition" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "http_method" varchar(10) DEFAULT 'GET' NOT NULL,
  "relative_path" varchar(250) NOT NULL,
  "version" varchar(10) DEFAULT 'v1' NOT NULL,
  "script" text,
  "roles" varchar(500),
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_ws_operation_route_uk"
    UNIQUE ("web_service_definition", "http_method", "relative_path", "version")
);
CREATE INDEX "sys_ws_operation_definition_idx" ON "sys_ws_operation" ("web_service_definition");

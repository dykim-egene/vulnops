-- P-14 (M9): 데이터 가져오기. 정의·맵·매핑은 메타데이터(update_synch=true), 가져오기·임시 행은 운영 데이터.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

CREATE TABLE "sys_import_source" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_import_source_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "api_name" varchar(100) NOT NULL,
  "format" varchar(20) NOT NULL,
  "charset" varchar(20) DEFAULT 'utf-8' NOT NULL,
  "delimiter" varchar(20) DEFAULT 'comma' NOT NULL,
  "row_path" varchar(255),
  "columns" jsonb,
  "split_column" varchar(80),
  "roles" varchar(255),
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_import_source_api_name_uk" UNIQUE ("api_name")
);
CREATE INDEX "sys_import_source_sys_scope_idx" ON "sys_import_source" ("sys_scope");
CREATE TRIGGER "sys_import_source_protect_delete" BEFORE DELETE ON "sys_import_source"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_transform_map" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_transform_map_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "source" uuid NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "target_table" varchar(80) NOT NULL,
  "match_filter" text,
  "on_match" varchar(20) DEFAULT 'update' NOT NULL,
  "on_no_match" varchar(20) DEFAULT 'insert' NOT NULL,
  "on_empty_key" varchar(20) DEFAULT 'error' NOT NULL,
  "before_script" text
);
CREATE INDEX "sys_transform_map_sys_scope_idx" ON "sys_transform_map" ("sys_scope");
CREATE INDEX "sys_transform_map_source_idx" ON "sys_transform_map" ("source");
CREATE TRIGGER "sys_transform_map_protect_delete" BEFORE DELETE ON "sys_transform_map"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_transform_entry" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_transform_entry_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "map" uuid NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "target_field" varchar(80) NOT NULL,
  "value_from" varchar(20) DEFAULT 'column' NOT NULL,
  "source_column" varchar(80),
  "constant_value" varchar(1000),
  "script" text,
  "match_key" boolean DEFAULT false NOT NULL,
  "apply_on" varchar(20) DEFAULT 'both' NOT NULL,
  "on_empty" varchar(20) DEFAULT 'ignore' NOT NULL,
  "value_map" jsonb,
  "reference_field" varchar(80),
  "on_invalid" varchar(20) DEFAULT 'error' NOT NULL,
  "date_format" varchar(60),
  "time_zone" varchar(60),
  "truncate" boolean DEFAULT false NOT NULL,
  CONSTRAINT "sys_transform_entry_map_field_uk" UNIQUE ("map", "target_field")
);
CREATE INDEX "sys_transform_entry_sys_scope_idx" ON "sys_transform_entry" ("sys_scope");
CREATE TRIGGER "sys_transform_entry_protect_delete" BEFORE DELETE ON "sys_transform_entry"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_import_set" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "number" varchar(40),
  "source" uuid NOT NULL,
  "file_name" varchar(255),
  "file_size" bigint DEFAULT 0 NOT NULL,
  "state" varchar(20) DEFAULT 'loaded' NOT NULL,
  "requested_by" uuid,
  "loaded_at" timestamptz,
  "started_at" timestamptz,
  "finished_at" timestamptz,
  "total_rows" integer DEFAULT 0 NOT NULL,
  "inserted_count" integer DEFAULT 0 NOT NULL,
  "updated_count" integer DEFAULT 0 NOT NULL,
  "unchanged_count" integer DEFAULT 0 NOT NULL,
  "skipped_count" integer DEFAULT 0 NOT NULL,
  "error_count" integer DEFAULT 0 NOT NULL,
  "error" varchar(1000),
  CONSTRAINT "sys_import_set_number_uk" UNIQUE ("number")
);
CREATE INDEX "sys_import_set_source_idx" ON "sys_import_set" ("source");
CREATE INDEX "sys_import_set_requested_by_idx" ON "sys_import_set" ("requested_by");
CREATE INDEX "sys_import_set_finished_at_idx" ON "sys_import_set" ("finished_at");

CREATE TABLE "sys_import_row" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "import_set" uuid NOT NULL,
  "sequence" integer NOT NULL,
  "row_number" integer NOT NULL,
  "data" jsonb NOT NULL,
  "state" varchar(20) DEFAULT 'pending' NOT NULL,
  "results" jsonb,
  "error" varchar(1000),
  CONSTRAINT "sys_import_row_set_sequence_uk" UNIQUE ("import_set", "sequence")
);
CREATE INDEX "sys_import_row_set_state_idx" ON "sys_import_row" ("import_set", "state", "sequence");

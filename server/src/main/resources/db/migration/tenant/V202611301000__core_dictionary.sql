-- P-01 코어 테이블: 스코프·딕셔너리·필드 타입·choice·번호·시스템 속성·패키지 이력
-- 테넌트 스키마(t_{key})마다 테넌트 DB 롤로 실행된다. search_path = 테넌트 스키마.
-- 이 파일의 테이블을 바꾸면 같은 PR에서 baseline-core 패키지의 sys_db_object/sys_dictionary도 갱신한다.

CREATE TABLE "sys_scope" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_scope_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "scope" varchar(100) NOT NULL,
  "name" varchar(100) NOT NULL,
  "version" varchar(40),
  "vendor" varchar(100),
  "short_description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_scope_scope_uk" UNIQUE ("scope")
);
CREATE INDEX "sys_scope_sys_scope_idx" ON "sys_scope" ("sys_scope");

CREATE TABLE "sys_glide_object" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_glide_object_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(40) NOT NULL,
  "label" varchar(80) NOT NULL,
  "scalar_type" varchar(40),
  "sql_type" varchar(40),
  "scalar_length" integer,
  "ui_type" varchar(40),
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_glide_object_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_glide_object_sys_scope_idx" ON "sys_glide_object" ("sys_scope");

CREATE TABLE "sys_db_object" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_db_object_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(80) NOT NULL,
  "label" varchar(100) NOT NULL,
  "super_class" uuid,
  "is_extendable" boolean DEFAULT false NOT NULL,
  "number_prefix" varchar(10),
  "update_synch" boolean DEFAULT false NOT NULL,
  "access" varchar(20) DEFAULT 'public' NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_db_object_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_db_object_super_class_idx" ON "sys_db_object" ("super_class");
CREATE INDEX "sys_db_object_sys_scope_idx" ON "sys_db_object" ("sys_scope");

CREATE TABLE "sys_dictionary" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_dictionary_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(80) NOT NULL,
  "element" varchar(80) DEFAULT '' NOT NULL,
  "column_label" varchar(100),
  "internal_type" varchar(40),
  "max_length" integer,
  "reference" varchar(80),
  "mandatory" boolean DEFAULT false NOT NULL,
  "read_only" boolean DEFAULT false NOT NULL,
  "unique" boolean DEFAULT false NOT NULL,
  "display" boolean DEFAULT false NOT NULL,
  "default_value" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_dictionary_name_element_uk" UNIQUE ("name", "element")
);
CREATE INDEX "sys_dictionary_sys_scope_idx" ON "sys_dictionary" ("sys_scope");

CREATE TABLE "sys_choice" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_choice_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(80) NOT NULL,
  "element" varchar(80) NOT NULL,
  "value" varchar(40) NOT NULL,
  "label" varchar(100) NOT NULL,
  "sequence" integer DEFAULT 0 NOT NULL,
  "language" varchar(10) DEFAULT 'en' NOT NULL,
  "inactive" boolean DEFAULT false NOT NULL,
  CONSTRAINT "sys_choice_name_element_value_language_uk" UNIQUE ("name", "element", "value", "language")
);
CREATE INDEX "sys_choice_sys_scope_idx" ON "sys_choice" ("sys_scope");

CREATE TABLE "sys_number" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_number_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "category" varchar(80) NOT NULL,
  "prefix" varchar(10) NOT NULL,
  "maximum_digits" integer DEFAULT 7 NOT NULL,
  CONSTRAINT "sys_number_category_uk" UNIQUE ("category")
);
CREATE INDEX "sys_number_sys_scope_idx" ON "sys_number" ("sys_scope");

CREATE TABLE "sys_number_counter" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "category" varchar(80) NOT NULL,
  "number" bigint DEFAULT 0 NOT NULL,
  CONSTRAINT "sys_number_counter_category_uk" UNIQUE ("category")
);

CREATE TABLE "sys_properties" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_properties_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "value" varchar(4000),
  "type" varchar(20) DEFAULT 'string' NOT NULL,
  "description" varchar(1000),
  "private" boolean DEFAULT false NOT NULL,
  CONSTRAINT "sys_properties_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_properties_sys_scope_idx" ON "sys_properties" ("sys_scope");

CREATE TABLE "sys_package_history" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "package" varchar(100) NOT NULL,
  "version" varchar(40) NOT NULL,
  "checksum" varchar(100) NOT NULL,
  "applied_on" timestamptz NOT NULL,
  "entries_applied" integer DEFAULT 0 NOT NULL,
  "entries_skipped" jsonb
);
CREATE INDEX "sys_package_history_package_applied_on_idx" ON "sys_package_history" ("package", "applied_on");

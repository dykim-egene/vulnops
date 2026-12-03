-- P-08 / P-09 (M5.1): 범용 렌더러 — 뷰·폼·리스트 레이아웃, 메뉴, 즐겨찾기·히스토리, 딕셔너리 attributes.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- 메타데이터 (update_synch=true): sys_ui_view, sys_ui_form, sys_ui_list, sys_app_application, sys_app_module
-- 사용자 데이터 (update_synch=false, no_audit=true): sys_ui_list_user, sys_ui_bookmark, sys_ui_navigator_history

-- P-08 §4 딕셔너리 확장 (expand): key=value 쉼표 구분, 허용 키만
ALTER TABLE "sys_dictionary" ADD COLUMN "attributes" varchar(1000);

CREATE TABLE "sys_ui_view" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_view_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(40) NOT NULL,
  "title" varchar(100),
  CONSTRAINT "sys_ui_view_name_uk" UNIQUE ("name")
);

CREATE TABLE "sys_ui_form" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_form_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "table" varchar(80) NOT NULL,
  "view" uuid NOT NULL,
  "layout" jsonb NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_ui_form_table_view_uk" UNIQUE ("table", "view")
);

CREATE TABLE "sys_ui_list" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_list_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "table" varchar(80) NOT NULL,
  "view" uuid NOT NULL,
  "columns" jsonb NOT NULL,
  "default_order" varchar(250),
  "page_size" integer DEFAULT 20 NOT NULL,
  CONSTRAINT "sys_ui_list_table_view_uk" UNIQUE ("table", "view")
);

CREATE TABLE "sys_ui_list_user" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "table" varchar(80) NOT NULL,
  "view" uuid NOT NULL,
  "columns" jsonb,
  "page_size" integer,
  CONSTRAINT "sys_ui_list_user_user_table_view_uk" UNIQUE ("user", "table", "view")
);

CREATE TABLE "sys_app_application" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_app_application_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "title" varchar(100) NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "roles" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  "hint" varchar(255),
  "description" varchar(1000)
);

CREATE TABLE "sys_app_module" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_app_module_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "title" varchar(100) NOT NULL,
  "application" uuid NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "link_type" varchar(40) DEFAULT 'LIST' NOT NULL,
  "name" varchar(80),
  "filter" text,
  "view_name" varchar(40),
  "query" varchar(1000),
  "roles" varchar(1000),
  "override_menu_roles" boolean DEFAULT false NOT NULL,
  "window_name" varchar(40),
  "active" boolean DEFAULT true NOT NULL,
  "hint" varchar(255)
);
CREATE INDEX "sys_app_module_application_idx" ON "sys_app_module" ("application");

CREATE TABLE "sys_ui_bookmark" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "title" varchar(255) NOT NULL,
  "url" varchar(1000) NOT NULL,
  "module" uuid,
  "order" integer DEFAULT 100 NOT NULL
);
CREATE INDEX "sys_ui_bookmark_user_idx" ON "sys_ui_bookmark" ("user");

CREATE TABLE "sys_ui_navigator_history" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "title" varchar(255) NOT NULL,
  "url" varchar(1000) NOT NULL,
  "table_name" varchar(80),
  "document_key" varchar(40),
  "visited_on" timestamptz NOT NULL
);
CREATE INDEX "sys_ui_navigator_history_user_idx" ON "sys_ui_navigator_history" ("user", "visited_on");

CREATE TRIGGER "sys_ui_view_protect_delete" BEFORE DELETE ON "sys_ui_view"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_ui_form_protect_delete" BEFORE DELETE ON "sys_ui_form"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_ui_list_protect_delete" BEFORE DELETE ON "sys_ui_list"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_app_application_protect_delete" BEFORE DELETE ON "sys_app_application"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_app_module_protect_delete" BEFORE DELETE ON "sys_app_module"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

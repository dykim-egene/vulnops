-- P-19 §3 (M7.5 1단계): 다국어 — 언어, UI 메시지, 라벨·값·텍스트 번역.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_glide_object와 함께 변경한다.

CREATE TABLE "sys_language" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_language_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "id" varchar(10) NOT NULL,
  "name" varchar(100) NOT NULL,
  "native_name" varchar(100) NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_language_id_uk" UNIQUE ("id")
);

CREATE TABLE "sys_ui_message" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_message_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "key" varchar(500) NOT NULL,
  "language" varchar(10) NOT NULL,
  "message" varchar(4000) NOT NULL,
  CONSTRAINT "sys_ui_message_key_language_sys_scope_uk" UNIQUE ("key", "language", "sys_scope")
);

CREATE TABLE "sys_documentation" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_documentation_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(80) NOT NULL,
  "element" varchar(80) DEFAULT '' NOT NULL,
  "language" varchar(10) NOT NULL,
  "label" varchar(255) NOT NULL,
  "plural" varchar(255),
  "hint" varchar(1000),
  "help" varchar(4000),
  CONSTRAINT "sys_documentation_name_element_language_uk" UNIQUE ("name", "element", "language")
);

CREATE TABLE "sys_translated" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_translated_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(80) NOT NULL,
  "element" varchar(80) NOT NULL,
  "value" varchar(255) NOT NULL,
  "language" varchar(10) NOT NULL,
  "label" varchar(255) NOT NULL,
  CONSTRAINT "sys_translated_name_element_value_language_uk" UNIQUE ("name", "element", "value", "language")
);

CREATE TABLE "sys_translated_text" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_translated_text_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "tablename" varchar(80) NOT NULL,
  "fieldname" varchar(80) NOT NULL,
  "documentkey" uuid NOT NULL,
  "language" varchar(10) NOT NULL,
  "value" varchar(65000) NOT NULL,
  CONSTRAINT "sys_translated_text_document_language_uk" UNIQUE ("tablename", "fieldname", "documentkey", "language")
);

-- baseline(protected) 레코드 삭제 방지 (P-01 §3)
CREATE TRIGGER "sys_language_protect_delete" BEFORE DELETE ON "sys_language"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_ui_message_protect_delete" BEFORE DELETE ON "sys_ui_message"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_documentation_protect_delete" BEFORE DELETE ON "sys_documentation"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_translated_protect_delete" BEFORE DELETE ON "sys_translated"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_translated_text_protect_delete" BEFORE DELETE ON "sys_translated_text"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

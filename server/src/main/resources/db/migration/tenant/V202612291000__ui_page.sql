-- P-20 (M9): UI 페이지. 메타데이터 (update_synch=true).
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

CREATE TABLE "sys_ui_page" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_ui_page_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "page_id" varchar(80) NOT NULL,
  "title" varchar(100) NOT NULL,
  "access" varchar(20) DEFAULT 'authenticated' NOT NULL,
  "show_shell" boolean DEFAULT true NOT NULL,
  "html" text,
  "css" text,
  "script" text,
  "messages" varchar(4000),
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_ui_page_page_id_uk" UNIQUE ("page_id")
);
CREATE INDEX "sys_ui_page_sys_scope_idx" ON "sys_ui_page" ("sys_scope");

-- baseline(protected) 레코드 삭제 방지 (P-01 §3)
CREATE TRIGGER "sys_ui_page_protect_delete" BEFORE DELETE ON "sys_ui_page"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

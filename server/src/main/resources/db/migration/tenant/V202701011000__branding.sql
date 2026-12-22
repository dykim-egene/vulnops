-- P-15 §A (M9): 고객별 브랜딩. 메타데이터 (update_synch=true).
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

CREATE TABLE "sys_branding" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_branding_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(40) NOT NULL,
  "active" boolean DEFAULT false NOT NULL,
  "title" varchar(80),
  "message" text,
  "accent_color" varchar(7),
  "background" varchar(20) DEFAULT 'plain' NOT NULL,
  "background_color" varchar(7),
  "layout" varchar(20) DEFAULT 'center' NOT NULL,
  "footer" varchar(200),
  CONSTRAINT "sys_branding_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_branding_sys_scope_idx" ON "sys_branding" ("sys_scope");

-- baseline(protected) 레코드 삭제 방지 (P-01 §3)
CREATE TRIGGER "sys_branding_protect_delete" BEFORE DELETE ON "sys_branding"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- P-15 §B·§C (M9): 포털 바로가기, 요청 분류·요청 양식·질문. 메타데이터 (update_synch=true).
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

CREATE TABLE "sys_request_category" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_request_category_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "title" varchar(80) NOT NULL,
  "description" varchar(200),
  "icon" varchar(40) DEFAULT 'folder' NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL
);
CREATE INDEX "sys_request_category_sys_scope_idx" ON "sys_request_category" ("sys_scope");

CREATE TABLE "sys_request_form" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_request_form_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "form_id" varchar(40) NOT NULL,
  "title" varchar(80) NOT NULL,
  "description" text,
  "category" uuid,
  "target_table" varchar(80) NOT NULL,
  "requester_field" varchar(80) NOT NULL,
  "state_field" varchar(80) DEFAULT 'state',
  "closed_states" varchar(200),
  "roles" varchar(1000),
  "script" text,
  "success_message" varchar(200),
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_request_form_form_id_uk" UNIQUE ("form_id")
);
CREATE INDEX "sys_request_form_sys_scope_idx" ON "sys_request_form" ("sys_scope");
CREATE INDEX "sys_request_form_category_idx" ON "sys_request_form" ("category");

CREATE TABLE "sys_request_question" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_request_question_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "form" uuid NOT NULL,
  "name" varchar(40) NOT NULL,
  "label" varchar(200) NOT NULL,
  "help" varchar(500),
  "type" varchar(20) DEFAULT 'string' NOT NULL,
  "mandatory" boolean DEFAULT false NOT NULL,
  "default_value" varchar(1000),
  "choices" jsonb,
  "reference_table" varchar(80),
  "max_length" integer,
  "field" varchar(80),
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_request_question_form_name_uk" UNIQUE ("form", "name")
);
CREATE INDEX "sys_request_question_sys_scope_idx" ON "sys_request_question" ("sys_scope");

CREATE TABLE "sys_portal_link" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_portal_link_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "title" varchar(80) NOT NULL,
  "description" varchar(200),
  "url" varchar(500) NOT NULL,
  "roles" varchar(1000),
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL
);
CREATE INDEX "sys_portal_link_sys_scope_idx" ON "sys_portal_link" ("sys_scope");

-- baseline(protected) 레코드 삭제 방지 (P-01 §3)
CREATE TRIGGER "sys_request_category_protect_delete" BEFORE DELETE ON "sys_request_category"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_request_form_protect_delete" BEFORE DELETE ON "sys_request_form"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_request_question_protect_delete" BEFORE DELETE ON "sys_request_question"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();
CREATE TRIGGER "sys_portal_link_protect_delete" BEFORE DELETE ON "sys_portal_link"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

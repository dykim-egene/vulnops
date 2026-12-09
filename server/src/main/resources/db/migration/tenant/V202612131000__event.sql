-- P-12 §A.7 (M8.2): 이벤트 등록부, 발생 기록, 스크립트 액션. baseline-core 패키지의 딕셔너리와 함께 변경한다.

CREATE TABLE "sysevent_register" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sysevent_register_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL CONSTRAINT "sysevent_register_name_uk" UNIQUE,
  "table_name" varchar(80),
  "description" varchar(1000)
);
CREATE TRIGGER "sysevent_register_protect_delete" BEFORE DELETE ON "sysevent_register"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sysevent_script_action" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sysevent_script_action_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "event_name" varchar(100) NOT NULL,
  -- 조건 편집기가 필드를 고를 테이블. 정하면 그 테이블의 레코드로 발생한 이벤트만 처리한다
  "table_name" varchar(80),
  "condition" text,
  "order" integer DEFAULT 100 NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "script" text
);
CREATE INDEX "sysevent_script_action_event_idx" ON "sysevent_script_action" ("event_name");
CREATE TRIGGER "sysevent_script_action_protect_delete" BEFORE DELETE ON "sysevent_script_action"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- 운영 데이터 (update_synch=false)
CREATE TABLE "sysevent" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "table_name" varchar(80),
  "document" uuid,
  "parm1" varchar(4000),
  "parm2" varchar(4000),
  "user" uuid,
  "state" varchar(20) DEFAULT 'ready' NOT NULL,
  "processed_at" timestamptz
);
CREATE INDEX "sysevent_name_idx" ON "sysevent" ("name", "sys_created_on");
CREATE INDEX "sysevent_created_idx" ON "sysevent" ("sys_created_on");
CREATE INDEX "sysevent_document_idx" ON "sysevent" ("document");
CREATE INDEX "sysevent_user_idx" ON "sysevent" ("user");

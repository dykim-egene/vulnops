-- P-12 §B.3·B.4 (M8.3): 알림, 메일 템플릿, 메일 레이아웃. baseline-core 패키지의 딕셔너리와 함께 변경한다.
-- 세 테이블 모두 메타데이터(update_synch=true)라 Update Set으로 이관된다

CREATE TABLE "sys_email_layout" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_email_layout_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL CONSTRAINT "sys_email_layout_name_uk" UNIQUE,
  "description" varchar(1000),
  -- 본문 자리는 body 변수로 표시한다
  "body" text
);
CREATE TRIGGER "sys_email_layout_protect_delete" BEFORE DELETE ON "sys_email_layout"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sysevent_email_template" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sysevent_email_template_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL CONSTRAINT "sysevent_email_template_name_uk" UNIQUE,
  -- 비우면 모든 테이블
  "table_name" varchar(80),
  "subject" text,
  "body" text,
  "layout" uuid
);
CREATE INDEX "sysevent_email_template_layout_idx" ON "sysevent_email_template" ("layout");
CREATE TRIGGER "sysevent_email_template_protect_delete" BEFORE DELETE ON "sysevent_email_template"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sysevent_email_action" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sysevent_email_action_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  -- 워크플로우·결재가 이름으로 호출한다
  "name" varchar(100) NOT NULL CONSTRAINT "sysevent_email_action_name_uk" UNIQUE,
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  "mandatory" boolean DEFAULT false NOT NULL,
  "table_name" varchar(80),
  -- 언제
  "send_when" varchar(20) DEFAULT 'record' NOT NULL,
  "action_insert" boolean DEFAULT true NOT NULL,
  "action_update" boolean DEFAULT false NOT NULL,
  "frequency" varchar(20) DEFAULT 'on_match' NOT NULL,
  "change_fields" varchar(1000),
  "include_children" boolean DEFAULT true NOT NULL,
  "event_name" varchar(100),
  "condition" text,
  "weight" integer DEFAULT 0 NOT NULL,
  -- 누구에게. 이관을 위해 사용자는 user_name, 그룹은 이름으로 저장한다 (쉼표 구분)
  "recipient_users" varchar(4000),
  "recipient_groups" varchar(4000),
  "recipient_fields" varchar(1000),
  "event_parm1" boolean DEFAULT false NOT NULL,
  "event_parm2" boolean DEFAULT false NOT NULL,
  "send_to_self" boolean DEFAULT false NOT NULL,
  -- 무엇을. 알림에 쓴 제목·본문이 템플릿보다 우선한다
  "template" uuid,
  "subject" text,
  "body" text,
  -- called 알림이 받는 변수: [{name, type, mandatory, default, example}]
  "variables" jsonb
);
CREATE INDEX "sysevent_email_action_table_idx" ON "sysevent_email_action" ("table_name");
CREATE INDEX "sysevent_email_action_event_idx" ON "sysevent_email_action" ("event_name");
CREATE INDEX "sysevent_email_action_template_idx" ON "sysevent_email_action" ("template");
CREATE TRIGGER "sysevent_email_action_protect_delete" BEFORE DELETE ON "sysevent_email_action"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- 어느 알림이 만든 메일인지. first_only 발송 빈도도 발송 로그로 판단한다
ALTER TABLE "sys_email" ADD COLUMN "notification" uuid;
ALTER TABLE "sys_email_log" ADD COLUMN "notification" uuid;
CREATE INDEX "sys_email_log_notification_idx" ON "sys_email_log" ("notification", "document");

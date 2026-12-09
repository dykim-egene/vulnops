-- P-23 (M8.3a): 결재. 양식·결재선 정의는 메타데이터(update_synch=true), 결재 문서·결재선 진행·결재자별 요청은 운영 데이터.
-- 운영 테이블은 결재 엔진만 쓴다 (RecordService.SYSTEM_MANAGED_TABLES)

CREATE TABLE "sys_approval_template" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_approval_template_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL CONSTRAINT "sys_approval_template_name_uk" UNIQUE,
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  "table_name" varchar(80) NOT NULL,
  -- 필드 변수를 쓸 수 있다. 비우면 양식 이름과 레코드 표시 값
  "subject" text,
  -- 결재 문서에 보이고 결재 중에 잠기는 필드 (쉼표 구분)
  "fields" varchar(1000),
  -- 워크플로우 없이 업무 폼·API에서 요청할 수 있는지
  "manual" boolean DEFAULT true NOT NULL
);
CREATE TRIGGER "sys_approval_template_protect_delete" BEFORE DELETE ON "sys_approval_template"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_approval_template_line" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_approval_template_line_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "template" uuid NOT NULL,
  "order" integer NOT NULL,
  "kind" varchar(20) DEFAULT 'approve' NOT NULL,
  "approver_type" varchar(20) NOT NULL,
  -- 사용자 ID·그룹 이름·필드 이름·Role 이름 (쉼표 구분). 요청할 때 선택이면 비운다
  "approvers" varchar(4000),
  "rule" varchar(20) DEFAULT 'one' NOT NULL,
  "rule_value" integer,
  "reject_rule" varchar(20) DEFAULT 'any' NOT NULL,
  "due_hours" integer,
  -- 전결·합의 (3단계)
  "allow_final" boolean DEFAULT false NOT NULL,
  "agree_continue" boolean DEFAULT false NOT NULL,
  CONSTRAINT "sys_approval_template_line_order_uk" UNIQUE ("template", "order")
);
CREATE TRIGGER "sys_approval_template_line_protect_delete" BEFORE DELETE ON "sys_approval_template_line"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_approval_request" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "number" varchar(40) CONSTRAINT "sys_approval_request_number_uk" UNIQUE,
  "template" uuid NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "document" uuid NOT NULL,
  "subject" varchar(500),
  "requested_by" uuid NOT NULL,
  "state" varchar(20) DEFAULT 'pending' NOT NULL,
  "source" varchar(20) DEFAULT 'manual' NOT NULL,
  -- 결과를 받을 쪽의 식별자 (예: 워크플로우 실행)
  "source_ref" uuid,
  -- 요청 시점의 필드 값 {field: {value, display_value}}
  "snapshot" jsonb,
  "fields" varchar(1000),
  -- 요청할 때 고른 결재자 {차수: [사용자]}
  "chosen" jsonb,
  "current_order" integer,
  "decided_on" timestamptz
);
CREATE INDEX "sys_approval_request_document_idx" ON "sys_approval_request" ("document", "state");
CREATE INDEX "sys_approval_request_requested_by_idx" ON "sys_approval_request" ("requested_by", "state");

CREATE TABLE "sys_approval_line" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "request" uuid NOT NULL,
  "order" integer NOT NULL,
  "kind" varchar(20) NOT NULL,
  -- 요청할 때 양식에서 복사한다. 결재자 명단은 그 차수가 시작될 때 정한다
  "approver_type" varchar(20) NOT NULL,
  "approvers" varchar(4000),
  "rule" varchar(20) NOT NULL,
  "rule_value" integer,
  "reject_rule" varchar(20) NOT NULL,
  "due_hours" integer,
  "allow_final" boolean DEFAULT false NOT NULL,
  "agree_continue" boolean DEFAULT false NOT NULL,
  "state" varchar(20) DEFAULT 'waiting' NOT NULL,
  "started_on" timestamptz,
  "due_on" timestamptz,
  "decided_on" timestamptz
);
CREATE INDEX "sys_approval_line_request_idx" ON "sys_approval_line" ("request", "order");

CREATE TABLE "sys_approval" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "request" uuid NOT NULL,
  "line" uuid NOT NULL,
  "approver" uuid NOT NULL,
  "state" varchar(30) DEFAULT 'requested' NOT NULL,
  "comments" varchar(4000),
  "decided_on" timestamptz,
  -- 대결이면 결정한 사람 (3단계)
  "decided_by" uuid
);
CREATE INDEX "sys_approval_request_idx" ON "sys_approval" ("request");
CREATE INDEX "sys_approval_approver_idx" ON "sys_approval" ("approver", "state");

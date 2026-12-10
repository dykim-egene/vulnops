-- P-13 (M8.4c): 사람이 하는 작업, 할당 규칙.
-- 작업은 운영 데이터이고 워크플로우 엔진만 쓴다 (RecordService.SYSTEM_MANAGED_TABLES). 할당 규칙은 메타데이터(update_synch=true).

CREATE TABLE "sys_workflow_task" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "run" uuid NOT NULL,
  "workflow" uuid NOT NULL,
  "step_id" varchar(100) NOT NULL,
  "label" varchar(200) NOT NULL,
  "table_name" varchar(80),
  "document" uuid,
  -- open / completed / cancelled
  "state" varchar(20) DEFAULT 'open' NOT NULL,
  "assigned_to" uuid,
  "assignment_group" uuid,
  "outcome" varchar(100),
  "comments" varchar(4000),
  "completed_by" uuid,
  "completed_on" timestamptz
);
CREATE INDEX "sys_workflow_task_assigned_idx" ON "sys_workflow_task" ("assigned_to", "state");
CREATE INDEX "sys_workflow_task_group_idx" ON "sys_workflow_task" ("assignment_group", "state");
CREATE INDEX "sys_workflow_task_document_idx" ON "sys_workflow_task" ("document", "state");
CREATE INDEX "sys_workflow_task_run_idx" ON "sys_workflow_task" ("run");

CREATE TABLE "sys_assignment_rule" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_assignment_rule_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "table_name" varchar(80) NOT NULL,
  -- Encoded Query. 비우면 모든 레코드
  "condition" text,
  "order" integer DEFAULT 100 NOT NULL,
  "group" uuid NOT NULL,
  -- group: 그룹에만 할당 / least_busy: 진행 중 작업이 가장 적은 구성원
  "pick" varchar(20) DEFAULT 'group' NOT NULL,
  "active" boolean DEFAULT true NOT NULL
);
CREATE TRIGGER "sys_assignment_rule_protect_delete" BEFORE DELETE ON "sys_assignment_rule"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- P-13 (M8.4a): 워크플로우 엔진. 정의·게시한 버전은 메타데이터(update_synch=true), 초안·실행·스텝 기록은 운영 데이터.
-- 버전·초안·실행 테이블은 워크플로우 엔진만 쓴다 (RecordService.SYSTEM_MANAGED_TABLES)

CREATE TABLE "sys_workflow" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_workflow_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL CONSTRAINT "sys_workflow_name_uk" UNIQUE,
  "table_name" varchar(80),
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  -- 게시한 버전 (엔진만 바꾼다). 비어 있으면 아직 게시하지 않았다
  "current_version" uuid,
  -- 실행 사용자. 비우면 시작한 사람
  "run_as" uuid,
  "order" integer DEFAULT 100 NOT NULL
);
CREATE TRIGGER "sys_workflow_protect_delete" BEFORE DELETE ON "sys_workflow"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_workflow_version" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_workflow_version_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "workflow" uuid NOT NULL,
  "version" integer NOT NULL,
  "definition" jsonb NOT NULL,
  "notes" varchar(4000) NOT NULL,
  "published_by" varchar(100) NOT NULL,
  "published_on" timestamptz NOT NULL,
  CONSTRAINT "sys_workflow_version_uk" UNIQUE ("workflow", "version")
);

CREATE TABLE "sys_workflow_draft" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "workflow" uuid NOT NULL CONSTRAINT "sys_workflow_draft_workflow_uk" UNIQUE,
  "definition" jsonb NOT NULL
);

CREATE TABLE "sys_workflow_run" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "workflow" uuid NOT NULL,
  "version" uuid NOT NULL,
  "table_name" varchar(80),
  "document" uuid,
  "status" varchar(20) DEFAULT 'running' NOT NULL,
  "stage" varchar(100),
  -- 다음에 실행할 명령 위치 (엔진 내부)
  "position" integer DEFAULT 0 NOT NULL,
  "steps_run" integer DEFAULT 0 NOT NULL,
  "started_by" uuid,
  "run_as" uuid,
  "trigger_type" varchar(30) NOT NULL,
  "depth" integer DEFAULT 0 NOT NULL,
  "parent_run" uuid,
  -- trigger.record·previous, variables, steps.{id} 출력
  "context" jsonb,
  "error" varchar(4000),
  "started_on" timestamptz NOT NULL DEFAULT now(),
  "ended_on" timestamptz
);
CREATE INDEX "sys_workflow_run_document_idx" ON "sys_workflow_run" ("document", "status");
CREATE INDEX "sys_workflow_run_workflow_idx" ON "sys_workflow_run" ("workflow", "status");

CREATE TABLE "sys_workflow_step_run" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "run" uuid NOT NULL,
  "step_id" varchar(100) NOT NULL,
  "step_type" varchar(30) NOT NULL,
  "action" varchar(80),
  "status" varchar(20) NOT NULL,
  "run_user" varchar(100),
  "inputs" jsonb,
  "outputs" jsonb,
  "error" varchar(4000),
  "started_on" timestamptz NOT NULL DEFAULT now(),
  "ended_on" timestamptz
);
CREATE INDEX "sys_workflow_step_run_run_idx" ON "sys_workflow_step_run" ("run", "started_on");

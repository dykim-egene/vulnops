-- P-13 (M8.4d-4a): 사용자 정의 액션. 정의·게시한 버전은 메타데이터(update_synch=true), 초안은 운영 데이터.
-- 버전·초안은 워크플로우 액션 API만 쓴다 (RecordService.SYSTEM_MANAGED_TABLES)

CREATE TABLE "sys_workflow_action" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_workflow_action_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  -- 워크플로우가 부르는 이름 (게시한 워크플로우가 쓰는 동안 바꿀 수 없다)
  "name" varchar(100) NOT NULL CONSTRAINT "sys_workflow_action_name_uk" UNIQUE,
  "label" varchar(100),
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL,
  -- 게시한 버전 (액션 API만 바꾼다). 비어 있으면 아직 게시하지 않았다
  "current_version" uuid
);
CREATE TRIGGER "sys_workflow_action_protect_delete" BEFORE DELETE ON "sys_workflow_action"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

CREATE TABLE "sys_workflow_action_version" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_workflow_action_version_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "action" uuid NOT NULL,
  "version" integer NOT NULL,
  "definition" jsonb NOT NULL,
  "notes" varchar(4000) NOT NULL,
  "published_by" varchar(100) NOT NULL,
  "published_on" timestamptz NOT NULL,
  CONSTRAINT "sys_workflow_action_version_uk" UNIQUE ("action", "version")
);

CREATE TABLE "sys_workflow_action_draft" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "action" uuid NOT NULL CONSTRAINT "sys_workflow_action_draft_action_uk" UNIQUE,
  "definition" jsonb NOT NULL
);

-- 게시한 워크플로우 버전이 부르는 액션 이름 (사용 중 표시·삭제 금지)
ALTER TABLE "sys_workflow_version" ADD COLUMN "actions" jsonb;

-- 액션 호출의 자식 실행: 실행하는 액션 버전 (workflow·version은 부른 워크플로우의 것)
ALTER TABLE "sys_workflow_run" ADD COLUMN "action_version" uuid;

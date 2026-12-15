-- P-13 (M8.4e-2a): 저장한 시험. 모의 실행 조건과 기대 결과를 워크플로우와 함께 이관한다(update_synch=true).
-- 게시할 때 사용 중인 시험을 모두 모의 실행하고 하나라도 실패하면 게시를 거부한다

CREATE TABLE "sys_workflow_test" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_workflow_test_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "workflow" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  -- 모의 실행 조건 (sys_id·values·inputs·outcomes·approvals·waits·event)
  "request" jsonb,
  -- 기대 결과 (status·stages·steps·values)
  "expected" jsonb,
  -- 마지막 실행 결과 (시험 실행이 쓴다)
  "last_result" varchar(20),
  "last_message" varchar(4000),
  "last_run_on" timestamptz,
  CONSTRAINT "sys_workflow_test_name_uk" UNIQUE ("workflow", "name")
);
CREATE TRIGGER "sys_workflow_test_protect_delete" BEFORE DELETE ON "sys_workflow_test"
  FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete();

-- P-13 M8.4e-2b 실제 실행 시험: 초안을 실제로 실행한다 (expand만)
-- 시험 실행은 게시한 버전이 없으므로 version을 비우고 시험한 정의를 실행 기록에 둔다
ALTER TABLE "sys_workflow_run" ALTER COLUMN "version" DROP NOT NULL;
ALTER TABLE "sys_workflow_run" ADD COLUMN "live_test_by" uuid;
ALTER TABLE "sys_workflow_run" ADD COLUMN "definition" jsonb;

-- 시험 실행에서 이어진 작업이 보내는 메일은 시험하는 사람에게만 (sys_user sys_id)
ALTER TABLE "sys_job" ADD COLUMN "mail_to" uuid;

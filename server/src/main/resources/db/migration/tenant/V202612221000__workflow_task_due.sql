-- P-13 (M8.4d-3b): 작업 기한. 기한이 지나면 정의의 처리(알림·담당자 변경·단계 이동)를 하고 overdue로 표시한다.
ALTER TABLE "sys_workflow_task" ADD COLUMN "due_on" timestamptz;
ALTER TABLE "sys_workflow_task" ADD COLUMN "overdue" boolean DEFAULT false NOT NULL;
CREATE INDEX "sys_workflow_task_due_idx" ON "sys_workflow_task" ("state", "due_on");

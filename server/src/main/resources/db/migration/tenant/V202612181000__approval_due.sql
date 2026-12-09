-- P-23 §12 (M8.3a 2단계): 기한이 지나 결재자에게 다시 알린 시각. 한 차수에 한 번만 알린다.
-- baseline-core 패키지의 딕셔너리와 함께 변경한다
ALTER TABLE "sys_approval_line" ADD COLUMN "overdue_on" timestamptz;
CREATE INDEX "sys_approval_line_due_idx" ON "sys_approval_line" ("due_on") WHERE "state" = 'pending' AND "overdue_on" IS NULL;

-- P-16 §8 (M8.5c-2): 결재 차수의 기한을 업무 시간으로 센다. 비우면 지금처럼 24시간 기준

ALTER TABLE "sys_approval_template_line" ADD COLUMN "calendar" uuid;
ALTER TABLE "sys_approval_line" ADD COLUMN "calendar" uuid;

-- P-16 §7 (M8.5c-1): 기준점 알림을 받을 사람. 기존 정의는 아무에게도 보내지 않는다

ALTER TABLE "sys_sla"
  ADD COLUMN "assignee_field" varchar(80),
  ADD COLUMN "group_field" varchar(80),
  ADD COLUMN "notify_assignee" boolean DEFAULT false NOT NULL,
  ADD COLUMN "notify_group" boolean DEFAULT false NOT NULL,
  ADD COLUMN "notify_manager" boolean DEFAULT false NOT NULL;

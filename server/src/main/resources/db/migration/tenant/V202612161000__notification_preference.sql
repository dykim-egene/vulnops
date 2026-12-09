-- P-12 §B.6 (M8.3): 내 알림 설정. 사용자가 끈 알림만 한 줄씩 남는다. 운영 데이터 (update_synch=false)
CREATE TABLE "sys_user_notification" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "notification" uuid NOT NULL,
  CONSTRAINT "sys_user_notification_user_notification_uk" UNIQUE ("user", "notification")
);
CREATE INDEX "sys_user_notification_notification_idx" ON "sys_user_notification" ("notification");

-- P-23 §10 (M8.3a 3단계): 결재 위임. 사용자가 기간을 정해 결재를 대신할 사람을 둔다. 운영 데이터 (update_synch=false)
-- 결정 시점이 starts~ends 안이면 대결자가 결재할 수 있다 (한 단계만, 2026-12-10 사용자 결정)
CREATE TABLE "sys_approval_delegate" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "delegate" uuid NOT NULL,
  "starts" timestamptz NOT NULL,
  "ends" timestamptz NOT NULL
);
CREATE INDEX "sys_approval_delegate_user_idx" ON "sys_approval_delegate" ("user", "ends");
CREATE INDEX "sys_approval_delegate_delegate_idx" ON "sys_approval_delegate" ("delegate", "ends");

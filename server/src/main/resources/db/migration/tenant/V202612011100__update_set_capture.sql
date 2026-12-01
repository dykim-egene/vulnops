-- P-07 §3 / P-03 §8 (M2 4단계): Update Set 캡처
-- 운영 데이터(update_synch=false). baseline-core 패키지의 sys_db_object/sys_dictionary와 함께 변경한다.

-- 사용자 기본설정 (name='sys_update_set' → 현재 Update Set sys_id)
CREATE TABLE "sys_user_preference" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "value" varchar(4000),
  CONSTRAINT "sys_user_preference_user_name_uk" UNIQUE ("user", "name")
);

-- 레코드별 버전 이력 (변경마다 1건, 비교·복원용)
CREATE TABLE "sys_update_version" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(250) NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "target_sys_id" uuid NOT NULL,
  "action" varchar(20) NOT NULL,
  "payload" jsonb,
  "source" uuid
);
CREATE INDEX "sys_update_version_name_idx" ON "sys_update_version" ("name", "sys_created_on");
CREATE INDEX "sys_update_version_source_idx" ON "sys_update_version" ("source");

-- 같은 세트 안에서 같은 레코드는 엔트리 1개 (upsert 키)
CREATE UNIQUE INDEX "sys_update_entry_update_set_name_uk" ON "sys_update_entry" ("update_set", "name");
DROP INDEX "sys_update_entry_update_set_name_idx";

-- 엔트리 적용 순서 (테넌트 안에서 전체 순서)
CREATE SEQUENCE "sys_update_entry_sequence_seq";

-- 스코프별 Default 세트는 1개 (동시 생성 방지). global(application null)은 COALESCE로 같은 키
CREATE UNIQUE INDEX "sys_update_set_default_uk" ON "sys_update_set"
  (COALESCE("application", '00000000-0000-0000-0000-000000000000'::uuid))
  WHERE "name" = 'Default';

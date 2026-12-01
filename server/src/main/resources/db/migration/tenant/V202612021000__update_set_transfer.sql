-- P-07 (M4): Update Set 이관 — Import(Loaded) → Preview → Commit → Back out.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.
-- 모두 운영 테이블 (update_synch=false). 쓰기는 Update Set 엔진 내부 쓰기 (캡처와 같은 취급, P-07 결정 로그),
-- 레코드 엔진으로는 system 컨텍스트만 쓸 수 있고 Table API로는 조회만 한다.

CREATE TABLE "sys_remote_update_set" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "origin_env" varchar(100),
  "scope" varchar(100) NOT NULL,
  "state" varchar(20) DEFAULT 'loaded' NOT NULL,
  "description" varchar(4000),
  "manifest" jsonb NOT NULL,
  "document" jsonb NOT NULL,
  "checksum" varchar(80),
  "committed_on" timestamptz,
  "backed_out_on" timestamptz
);
CREATE INDEX "sys_remote_update_set_state_idx" ON "sys_remote_update_set" ("state");

CREATE TABLE "sys_remote_update_entry" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "remote_update_set" uuid NOT NULL,
  "name" varchar(250) NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "target_sys_id" uuid NOT NULL,
  "action" varchar(20) NOT NULL,
  "payload" jsonb,
  "base_mod_count" integer,
  "sequence" integer NOT NULL,
  CONSTRAINT "sys_remote_update_entry_set_name_uk" UNIQUE ("remote_update_set", "name")
);

CREATE TABLE "sys_update_preview_problem" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "remote_update_set" uuid NOT NULL,
  "entry" uuid,
  "type" varchar(20) NOT NULL,
  "code" varchar(40) NOT NULL,
  "description" varchar(4000) NOT NULL,
  "allowed_resolutions" varchar(40) DEFAULT '' NOT NULL,
  "resolution" varchar(20)
);
CREATE INDEX "sys_update_preview_problem_set_idx" ON "sys_update_preview_problem" ("remote_update_set");

CREATE TABLE "sys_update_backout" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "remote_update_set" uuid NOT NULL,
  "sequence" integer NOT NULL,
  "table_name" varchar(80) NOT NULL,
  "target_sys_id" uuid NOT NULL,
  "existed" boolean NOT NULL,
  "payload" jsonb,
  "mod_count_after" integer
);
CREATE INDEX "sys_update_backout_set_idx" ON "sys_update_backout" ("remote_update_set", "sequence");

-- Commit이 쓴 버전은 로컬 Update Set이 아니라 Remote Update Set이 출처다
ALTER TABLE "sys_update_version" ADD COLUMN "remote_update_set" uuid;

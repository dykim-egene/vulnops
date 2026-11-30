-- P-01 코어 테이블: 사용자·Role·그룹·ACL
-- 테넌트 스키마(t_{key})마다 테넌트 DB 롤로 실행된다. search_path = 테넌트 스키마.
-- 이 파일의 테이블을 바꾸면 같은 PR에서 baseline-core 패키지의 sys_db_object/sys_dictionary도 갱신한다.

CREATE TABLE "sys_user" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user_name" varchar(100) NOT NULL,
  "name" varchar(200),
  "email" varchar(100),
  "password_hash" varchar(255),
  "active" boolean DEFAULT true NOT NULL,
  "locked_out" boolean DEFAULT false NOT NULL,
  "failed_attempts" integer DEFAULT 0 NOT NULL,
  "time_zone" varchar(40),
  "language" varchar(10),
  "user_type" varchar(20) DEFAULT 'human' NOT NULL,
  "last_login_time" timestamptz,
  CONSTRAINT "sys_user_user_name_uk" UNIQUE ("user_name")
);

CREATE TABLE "sys_user_role" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_user_role_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "description" varchar(1000),
  "elevated_privilege" boolean DEFAULT false NOT NULL,
  "assignable_by" uuid,
  CONSTRAINT "sys_user_role_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_user_role_assignable_by_idx" ON "sys_user_role" ("assignable_by");
CREATE INDEX "sys_user_role_sys_scope_idx" ON "sys_user_role" ("sys_scope");

CREATE TABLE "sys_user_role_contains" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_user_role_contains_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "role" uuid NOT NULL,
  "contains" uuid NOT NULL,
  CONSTRAINT "sys_user_role_contains_role_contains_uk" UNIQUE ("role", "contains")
);
CREATE INDEX "sys_user_role_contains_contains_idx" ON "sys_user_role_contains" ("contains");
CREATE INDEX "sys_user_role_contains_sys_scope_idx" ON "sys_user_role_contains" ("sys_scope");

CREATE TABLE "sys_user_has_role" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "role" uuid NOT NULL,
  "inherited" boolean DEFAULT false NOT NULL,
  "granted_by" uuid,
  CONSTRAINT "sys_user_has_role_user_role_granted_by_uk" UNIQUE NULLS NOT DISTINCT ("user", "role", "granted_by")
);
CREATE INDEX "sys_user_has_role_role_idx" ON "sys_user_has_role" ("role");
CREATE INDEX "sys_user_has_role_granted_by_idx" ON "sys_user_has_role" ("granted_by");

CREATE TABLE "sys_user_group" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "description" varchar(1000),
  "manager" uuid,
  "email" varchar(100),
  "parent" uuid,
  "active" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_user_group_name_uk" UNIQUE ("name")
);
CREATE INDEX "sys_user_group_manager_idx" ON "sys_user_group" ("manager");
CREATE INDEX "sys_user_group_parent_idx" ON "sys_user_group" ("parent");

CREATE TABLE "sys_user_grmember" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "user" uuid NOT NULL,
  "group" uuid NOT NULL,
  CONSTRAINT "sys_user_grmember_user_group_uk" UNIQUE ("user", "group")
);
CREATE INDEX "sys_user_grmember_group_idx" ON "sys_user_grmember" ("group");

CREATE TABLE "sys_group_has_role" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "group" uuid NOT NULL,
  "role" uuid NOT NULL,
  "inherits" boolean DEFAULT true NOT NULL,
  CONSTRAINT "sys_group_has_role_group_role_uk" UNIQUE ("group", "role")
);
CREATE INDEX "sys_group_has_role_role_idx" ON "sys_group_has_role" ("role");

CREATE TABLE "sys_security_acl" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_security_acl_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(200) NOT NULL,
  "type" varchar(40) DEFAULT 'record' NOT NULL,
  "operation" varchar(40) NOT NULL,
  "condition" text,
  "script" text,
  "admin_overrides" boolean DEFAULT true NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000)
);
CREATE INDEX "sys_security_acl_name_operation_idx" ON "sys_security_acl" ("name", "operation");
CREATE INDEX "sys_security_acl_sys_scope_idx" ON "sys_security_acl" ("sys_scope");

CREATE TABLE "sys_security_acl_role" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_security_acl_role_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "acl" uuid NOT NULL,
  "role" uuid NOT NULL,
  CONSTRAINT "sys_security_acl_role_acl_role_uk" UNIQUE ("acl", "role")
);
CREATE INDEX "sys_security_acl_role_role_idx" ON "sys_security_acl_role" ("role");
CREATE INDEX "sys_security_acl_role_sys_scope_idx" ON "sys_security_acl_role" ("sys_scope");

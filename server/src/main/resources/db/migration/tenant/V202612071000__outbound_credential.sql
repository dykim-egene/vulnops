-- P-10 §6 (M7.3): 자격증명, Outbound REST 메시지, 원격 인스턴스.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

-- 운영 데이터 (update_synch=false): 환경마다 따로 등록, Update Set 캡처·Export 대상이 아니다
CREATE TABLE "sys_credential" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "alias" varchar(80) NOT NULL,
  "type" varchar(40) NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "user_name" varchar(255),
  "header_name" varchar(100),
  "client_id" varchar(255),
  "token_url" varchar(1024),
  -- 이 자격증명을 보낼 수 있는 호스트 (api.example.com, *.example.com 쉼표 구분). OAuth는 token_url 호스트도 포함해야 한다
  "allowed_hosts" varchar(1000) NOT NULL,
  -- internal_type=password2: AES-GCM 암호문 (v{키버전}:base64), 조회·감사에 노출되지 않는다
  "secret" text,
  "description" varchar(1000),
  CONSTRAINT "sys_credential_alias_uk" UNIQUE ("alias")
);

-- 메타데이터 (update_synch=true, 스코프 보유)
CREATE TABLE "sys_rest_message" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_rest_message_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "endpoint" varchar(1024) NOT NULL,
  "credential_alias" varchar(80),
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  CONSTRAINT "sys_rest_message_scope_name_uk" UNIQUE ("sys_scope", "name")
);

CREATE TABLE "sys_rest_message_fn" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_rest_message_fn_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "rest_message" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "http_method" varchar(10) DEFAULT 'GET' NOT NULL,
  "path" varchar(1024),
  "query" varchar(4000),
  "headers" varchar(4000),
  "body" varchar(65000),
  "timeout_ms" integer,
  CONSTRAINT "sys_rest_message_fn_name_uk" UNIQUE ("rest_message", "name")
);
CREATE INDEX "sys_rest_message_fn_message_idx" ON "sys_rest_message_fn" ("rest_message");

-- 운영 데이터 (update_synch=false)
CREATE TABLE "sys_remote_instance" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "url" varchar(1024) NOT NULL,
  "credential_alias" varchar(80) NOT NULL,
  "active" boolean DEFAULT true NOT NULL,
  "description" varchar(1000),
  "last_retrieved_on" timestamptz
);

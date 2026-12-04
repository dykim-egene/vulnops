-- P-10 §4 (M7.4): ws_access, REST API Explorer 테스트 컬렉션·케이스·결과.
-- baseline-core 패키지의 sys_db_object/sys_dictionary/sys_choice와 함께 변경한다.

-- expand: 기본 true (기존 테이블은 그대로 연계 허용)
ALTER TABLE "sys_db_object" ADD COLUMN "ws_access" boolean DEFAULT true NOT NULL;

-- 메타데이터 (update_synch=true, 스코프 보유) — 앱의 API 회귀 테스트로 함께 이관된다
CREATE TABLE "sys_rest_test_collection" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_rest_test_collection_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "name" varchar(100) NOT NULL,
  "description" varchar(1000),
  "active" boolean DEFAULT true NOT NULL
);

CREATE TABLE "sys_rest_test" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "sys_scope" uuid NOT NULL,
  "sys_update_name" varchar(250) GENERATED ALWAYS AS ('sys_rest_test_' || sys_id::text) STORED NOT NULL,
  "sys_policy" varchar(20) DEFAULT '' NOT NULL,
  "collection" uuid NOT NULL,
  "name" varchar(100) NOT NULL,
  "order" integer DEFAULT 100 NOT NULL,
  "http_method" varchar(10) DEFAULT 'GET' NOT NULL,
  "path" varchar(1024) NOT NULL,
  "query" varchar(4000),
  "headers" varchar(4000),
  "body" varchar(65000),
  "expected_status" integer,
  "assertions" varchar(8000),
  "extract" varchar(4000),
  "active" boolean DEFAULT true NOT NULL
);
CREATE INDEX "sys_rest_test_collection_idx" ON "sys_rest_test" ("collection");

-- 운영 데이터 (update_synch=false): 실행 결과. 응답 본문은 저장하지 않는다
CREATE TABLE "sys_rest_test_result" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "collection" uuid,
  "test" uuid,
  "run_id" uuid NOT NULL,
  "run_as" varchar(255),
  "status" integer DEFAULT 0 NOT NULL,
  "passed" boolean DEFAULT false NOT NULL,
  "duration_ms" integer DEFAULT 0 NOT NULL,
  "message" varchar(4000)
);
CREATE INDEX "sys_rest_test_result_run_idx" ON "sys_rest_test_result" ("run_id");
CREATE INDEX "sys_rest_test_result_created_idx" ON "sys_rest_test_result" ("sys_created_on");

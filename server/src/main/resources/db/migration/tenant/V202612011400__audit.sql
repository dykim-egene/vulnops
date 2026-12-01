-- P-11 §A (M3): 필드 단위 감사 이력. 운영 데이터(update_synch=false, no_audit=true).
-- baseline-core 패키지의 sys_db_object/sys_dictionary와 함께 변경한다.
-- oldvalue/newvalue는 길이 제한 없는 varchar (딕셔너리 string, max_length=null — 삭제 스냅샷 JSON 포함).
-- 쓰기는 AuditWriter 내부 JDBC만 (레코드 엔진은 sys_audit 쓰기를 항상 거부).

CREATE TABLE "sys_audit" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "tablename" varchar(80) NOT NULL,
  "documentkey" uuid NOT NULL,
  "fieldname" varchar(80) NOT NULL,
  "oldvalue" varchar,
  "newvalue" varchar,
  "user" varchar(100) NOT NULL,
  "reason" varchar(255),
  "record_checkpoint" integer NOT NULL,
  "operation" varchar(10) NOT NULL
);
CREATE INDEX "sys_audit_document_idx" ON "sys_audit" ("tablename", "documentkey", "sys_created_on");
CREATE INDEX "sys_audit_created_on_idx" ON "sys_audit" ("sys_created_on");

-- true면 해당 테이블 변경을 sys_audit에 기록하지 않는다
ALTER TABLE "sys_db_object" ADD COLUMN "no_audit" boolean DEFAULT false NOT NULL;

-- 패키지 적용 순서를 시계가 아닌 시퀀스로 판단한다 (시계 역행 시 applied_on 순서가 뒤집히는 문제, P-03 결정 로그).
-- expand: nullable 컬럼 + 기본값 → 기존 행은 applied_on 순서로 채운다. baseline-core의 sys_dictionary와 함께 변경한다.

CREATE SEQUENCE "sys_package_history_sequence_seq";
ALTER TABLE "sys_package_history" ADD COLUMN "sequence" bigint;
UPDATE "sys_package_history" h SET "sequence" = o.rn
  FROM (SELECT sys_id, row_number() OVER (ORDER BY applied_on, sys_id) AS rn FROM "sys_package_history") o
 WHERE h.sys_id = o.sys_id;
SELECT setval('sys_package_history_sequence_seq', COALESCE((SELECT max("sequence") FROM "sys_package_history"), 0) + 1, false);
ALTER TABLE "sys_package_history" ALTER COLUMN "sequence" SET DEFAULT nextval('sys_package_history_sequence_seq');
ALTER SEQUENCE "sys_package_history_sequence_seq" OWNED BY "sys_package_history"."sequence";
CREATE INDEX "sys_package_history_package_sequence_idx" ON "sys_package_history" ("package", "sequence");

-- P-14 2단계: 상태 completed_with_errors(21자)가 들어가도록 넓힌다 (늘리기만 하므로 이전 버전과 함께 돌아도 된다)
ALTER TABLE "sys_import_set" ALTER COLUMN "state" TYPE varchar(40);

-- P-04 §8 (M3): 세션 단위 elevated Role 활성화, Impersonate 상태.
-- baseline-core 패키지의 sys_dictionary와 함께 변경한다.

-- 활성화한 elevated Role 이름 (쉼표 구분). 세션이 끝나면 함께 소멸한다.
ALTER TABLE "sys_user_session" ADD COLUMN "elevated_roles" varchar(1000);
-- 가장 중인 대상 사용자 (null이면 가장 안 함). 토큰 sub = 이 값, act.sub = 세션 user
ALTER TABLE "sys_user_session" ADD COLUMN "impersonated_user" uuid;

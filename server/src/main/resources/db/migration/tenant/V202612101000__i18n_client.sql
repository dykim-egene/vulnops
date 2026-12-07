-- P-19 (M7.5 2단계): Client Script 메시지 키, 가장 세션의 언어.
-- baseline-core 패키지의 sys_dictionary와 함께 변경한다.

-- getMessage()로 쓸 메시지 키 (한 줄에 하나). 폼 번들이 이 키의 문구만 함께 보낸다
ALTER TABLE "sys_client_script" ADD COLUMN "messages" varchar(4000);
-- 가장 중에 고른 언어 (null이면 가장한 사용자의 언어). 가장을 시작·종료하면 비운다
ALTER TABLE "sys_user_session" ADD COLUMN "impersonation_language" varchar(10);

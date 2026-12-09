-- P-12 §B.1·B.7 (M8.3): 메일 설정, 메일, 발송 로그. baseline-core 패키지의 딕셔너리와 함께 변경한다. 모두 운영 데이터 (update_synch=false)

-- 테넌트에 한 건. 여기서 만들고 화면·API로 추가하거나 지울 수 없다
CREATE TABLE "sys_email_account" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "name" varchar(100) NOT NULL,
  "mode" varchar(20) DEFAULT 'on' NOT NULL,
  "test_address" varchar(100),
  "from_name" varchar(100),
  "reply_to" varchar(100),
  "server" varchar(20) DEFAULT 'platform' NOT NULL,
  "host" varchar(255),
  "port" integer,
  "security" varchar(20) DEFAULT 'starttls' NOT NULL,
  "username" varchar(200),
  "password" text,
  "from_address" varchar(100)
);
INSERT INTO "sys_email_account" ("sys_id", "sys_created_by", "sys_updated_by", "name")
VALUES (gen_random_uuid(), 'system', 'system', 'Mail settings');

-- 수신자 한 명에게 보내는 메일 한 통의 현재 상태
CREATE TABLE "sys_email" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "subject" varchar(500) NOT NULL,
  "state" varchar(20) DEFAULT 'ready' NOT NULL,
  "reason" varchar(40),
  "source" varchar(40) NOT NULL,
  "table_name" varchar(80),
  "document" uuid,
  "recipient" uuid,
  "address" varchar(100) NOT NULL,
  "delivered_to" varchar(100),
  "server" varchar(20),
  "smtp_code" integer,
  "attempts" integer DEFAULT 0 NOT NULL,
  "message_id" varchar(255),
  "sent_at" timestamptz,
  -- 발송하거나 건너뛰면 지운다. 딕셔너리에서 비활성이라 조회할 수 없다
  "body_html" text,
  "body_text" text
);
CREATE INDEX "sys_email_created_idx" ON "sys_email" ("sys_created_on");
CREATE INDEX "sys_email_recipient_idx" ON "sys_email" ("recipient");
CREATE INDEX "sys_email_document_idx" ON "sys_email" ("document");
CREATE INDEX "sys_email_open_idx" ON "sys_email" ("state") WHERE "state" IN ('ready', 'sending');

-- 쌓기만 하는 로그. 메일이 먼저 지워져도 읽을 수 있게 수신자·제목을 함께 저장한다
CREATE TABLE "sys_email_log" (
  "sys_id" uuid NOT NULL PRIMARY KEY,
  "sys_created_on" timestamptz NOT NULL DEFAULT now(),
  "sys_created_by" varchar(100) NOT NULL,
  "sys_updated_on" timestamptz NOT NULL DEFAULT now(),
  "sys_updated_by" varchar(100) NOT NULL,
  "sys_mod_count" integer DEFAULT 0 NOT NULL,
  "email" uuid NOT NULL,
  "event" varchar(20) NOT NULL,
  "reason" varchar(40),
  "attempt" integer DEFAULT 0 NOT NULL,
  "source" varchar(40) NOT NULL,
  "table_name" varchar(80),
  "document" uuid,
  "recipient" uuid,
  "address" varchar(100) NOT NULL,
  "delivered_to" varchar(100),
  "subject" varchar(500) NOT NULL,
  "server" varchar(20),
  "smtp_code" integer,
  "duration_ms" integer
);
CREATE INDEX "sys_email_log_email_idx" ON "sys_email_log" ("email", "sys_created_on");
CREATE INDEX "sys_email_log_created_idx" ON "sys_email_log" ("sys_created_on");
CREATE INDEX "sys_email_log_recipient_idx" ON "sys_email_log" ("recipient");
CREATE INDEX "sys_email_log_document_idx" ON "sys_email_log" ("document");

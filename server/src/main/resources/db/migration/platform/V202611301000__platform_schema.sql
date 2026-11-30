-- P-01: platform 스키마 (테넌트 공통 정보만, ADR-001)
-- 테넌트 DB 롤(t_{key})은 이 스키마에 접근 권한이 없다.

CREATE TABLE platform_tenant (
  sys_id      uuid PRIMARY KEY,
  tenant_key  varchar(30)  NOT NULL,
  name        varchar(100) NOT NULL,
  status      varchar(20)  NOT NULL,
  schema_name varchar(63)  NOT NULL,
  last_error  varchar(1000),
  created_on  timestamptz  NOT NULL DEFAULT now(),
  updated_on  timestamptz  NOT NULL DEFAULT now(),
  CONSTRAINT platform_tenant_key_uk UNIQUE (tenant_key),
  CONSTRAINT platform_tenant_schema_uk UNIQUE (schema_name),
  CONSTRAINT platform_tenant_key_ck CHECK (tenant_key ~ '^[a-z][a-z0-9_]{1,29}$'),
  CONSTRAINT platform_tenant_status_ck CHECK (status IN ('provisioning', 'active', 'failed', 'suspended'))
);

-- 플랫폼 운영자 (테넌트 생성·관리). 로그인은 P-04에서 연결한다.
CREATE TABLE platform_operator (
  sys_id          uuid PRIMARY KEY,
  user_name       varchar(100) NOT NULL,
  name            varchar(200),
  email           varchar(100),
  password_hash   varchar(255),
  active          boolean NOT NULL DEFAULT true,
  locked_out      boolean NOT NULL DEFAULT false,
  failed_attempts integer NOT NULL DEFAULT 0,
  last_login_time timestamptz,
  created_on      timestamptz NOT NULL DEFAULT now(),
  updated_on      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT platform_operator_user_name_uk UNIQUE (user_name)
);

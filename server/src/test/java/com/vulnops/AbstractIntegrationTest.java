package com.vulnops;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * 통합 테스트 공통 설정. 같은 설정을 공유하므로 Spring 컨텍스트와 PostgreSQL 컨테이너가 테스트 클래스 간에 재사용된다.
 *
 * <p>기동 시 기본 테넌트 {@value #DEMO}가 자동 프로비저닝된다 (local 프로필과 같은 동작).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = {
      "vulnops.cors.allowed-origins=http://localhost:5173",
      "vulnops.tenants.default-tenant.enabled=true",
      "vulnops.tenants.default-tenant.key=" + AbstractIntegrationTest.DEMO,
      "vulnops.tenants.default-tenant.name=Demo",
      "vulnops.tenants.default-tenant.admin-password=" + AbstractIntegrationTest.ADMIN_PASSWORD,
      "vulnops.auth.allow-ephemeral-key=true",
      "vulnops.crypto.master-key=test-master-key-0123456789abcdefghijklmnop",
      // 테스트용 로컬 HTTP 서버(127.0.0.1) 호출 허용. SSRF 차단 자체는 OutboundAddressPolicyTest·사설 IP 차단 테스트에서
      "vulnops.outbound.allow-private-networks=true",
      "vulnops.outbound.allow-http=true",
      // 테스트 클래스들이 같은 IP로 로그인하므로 속도 제한을 넉넉히 (제한 자체는 단위 테스트)
      "vulnops.auth.login-rate-limit-per-minute=10000",
      "vulnops.auth.oauth-token-ip-rate-limit-per-minute=10000"
    })
public abstract class AbstractIntegrationTest {

  protected static final String DEMO = "demo";
  protected static final String ADMIN_PASSWORD = "test-admin-password-1";
}

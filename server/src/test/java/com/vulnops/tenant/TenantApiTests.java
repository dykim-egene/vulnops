package com.vulnops.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class TenantApiTests extends AbstractIntegrationTest {

  private static final String BODY =
      """
      {"tenantKey":"apit1","name":"API Tenant","adminPassword":"api-admin-password"}
      """;

  @Autowired MockMvcTester mvc;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantProvisioner provisioner;

  @Test
  void anonymousIsUnauthorized() {
    assertThat(mvc.get().uri("/api/platform/tenants/demo")).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  @WithMockUser(roles = "ADMIN")
  void nonOperatorIsForbidden() {
    assertThat(mvc.get().uri("/api/platform/tenants/demo")).hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  @WithMockUser(roles = "PLATFORM_OPERATOR")
  void operatorCreatesGetsAndReappliesTenant() {
    assertThat(
            mvc.post()
                .uri("/api/platform/tenants")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY))
        .hasStatus(HttpStatus.CREATED)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo("active");
    assertThat(
            mvc.post()
                .uri("/api/platform/tenants")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("TENANT_EXISTS");
    assertThat(mvc.get().uri("/api/platform/tenants/apit1"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.schemaName")
        .isEqualTo("t_apit1");
    assertThat(mvc.post().uri("/api/platform/tenants/apit1/packages/apply"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$[*].status")
        .asArray()
        .containsOnly("UNCHANGED");
  }

  @Test
  @WithMockUser(roles = "PLATFORM_OPERATOR")
  void unknownOrInvalidTenantIsNotFound() {
    assertThat(mvc.get().uri("/api/platform/tenants/nope")).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.get().uri("/api/platform/tenants/BAD-KEY")).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  @WithMockUser(roles = "PLATFORM_OPERATOR")
  void invalidRequestIsBadRequest() {
    assertThat(
            mvc.post()
                .uri("/api/platform/tenants")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"tenantKey\":\"Bad Key\",\"name\":\"x\",\"adminPassword\":\"short\"}"))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  @WithMockUser(roles = "PLATFORM_OPERATOR")
  void newKeyMustBeUsableInTheCustomerAddress() {
    for (String key : new String[] {"with_underscore", "dev", "ops", "www"}) {
      assertThat(
              mvc.post()
                  .uri("/api/platform/tenants")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(BODY.replace("apit1", key)))
          .as(key)
          .hasStatus(HttpStatus.BAD_REQUEST)
          .bodyJson()
          .extractingPath("$.code")
          .isEqualTo("INVALID_TENANT_KEY");
      assertThat(mvc.get().uri("/api/platform/tenants/" + key)).hasStatus(HttpStatus.NOT_FOUND);
    }
  }

  /** 이전 규칙으로 등록된 {@code _} 키는 재시도·업그레이드가 계속 된다 (P-04 §11.5) */
  @Test
  void registeredUnderscoreKeyStillWorks() {
    TenantKey key = TenantKey.of("old_key");
    tenants.insertIfAbsent(key, "Old key");
    tenants.updateStatus(key, TenantStatus.FAILED, "test");
    assertThat(provisioner.provision(key, "Old key", "old-key-admin-password").status())
        .isEqualTo(TenantStatus.ACTIVE);
    assertThat(provisioner.upgrade(key)).isNotEmpty();
  }
}

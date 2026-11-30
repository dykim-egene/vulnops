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
      {"tenantKey":"api_t1","name":"API Tenant","adminPassword":"api-admin-password"}
      """;

  @Autowired MockMvcTester mvc;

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
    assertThat(mvc.get().uri("/api/platform/tenants/api_t1"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.schemaName")
        .isEqualTo("t_api_t1");
    assertThat(mvc.post().uri("/api/platform/tenants/api_t1/packages/apply"))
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
}

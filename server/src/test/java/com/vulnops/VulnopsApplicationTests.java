package com.vulnops;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** M0 샘플: Testcontainers PostgreSQL 위에서 컨텍스트 기동, health 공개, 나머지 보호를 확인한다. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "vulnops.cors.allowed-origins=http://localhost:5173")
class VulnopsApplicationTests {

  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;

  @Test
  void connectsToPostgres16() {
    String version = jdbc.sql("show server_version").query(String.class).single();
    assertThat(version).startsWith("16.");
  }

  @Test
  void healthIsPublicAndUp() {
    assertThat(mvc.get().uri("/actuator/health"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo("UP");
  }

  @Test
  void infoExposesAppVersion() {
    assertThat(mvc.get().uri("/actuator/info"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.app.version")
        .isEqualTo("dev");
  }

  @Test
  void otherEndpointsRequireAuthentication() {
    assertThat(mvc.get().uri("/api/now/table/sys_user")).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(mvc.get().uri("/actuator/env")).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void corsAllowsOnlyConfiguredOrigins() {
    assertThat(
            mvc.options()
                .uri("/actuator/health")
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "GET"))
        .hasStatusOk()
        .hasHeader("Access-Control-Allow-Origin", "http://localhost:5173");
    assertThat(
            mvc.options()
                .uri("/actuator/health")
                .header("Origin", "https://evil.example")
                .header("Access-Control-Request-Method", "GET"))
        .hasStatus(HttpStatus.FORBIDDEN);
  }
}

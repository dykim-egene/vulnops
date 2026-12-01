package com.vulnops.platform.security.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.AbstractIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class OperatorBootstrapTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "operator-password-123";

  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;
  @Autowired PasswordEncoder passwordEncoder;

  @Test
  void createsOperatorOnceAndCanLogIn() {
    String name = "op_boot_" + UUID.randomUUID().toString().substring(0, 8);

    assertThat(runner(true, name, PASSWORD).bootstrap()).isTrue();
    String hash = hashOf(name);
    assertThat(hash).isNotEqualTo(PASSWORD);
    assertThat(login(name, PASSWORD)).isEqualTo(200);

    // 재기동: 중복 생성·비밀번호 덮어쓰기 없음
    assertThat(runner(true, name, "another-password-456").bootstrap()).isFalse();
    assertThat(hashOf(name)).isEqualTo(hash);
    assertThat(count(name)).isEqualTo(1);
  }

  @Test
  void skippedWhenDisabledOrPasswordBlank() {
    String name = "op_boot_" + UUID.randomUUID().toString().substring(0, 8);

    assertThat(runner(false, name, PASSWORD).bootstrap()).isFalse();
    assertThat(runner(true, name, "").bootstrap()).isFalse();
    assertThat(runner(true, name, null).bootstrap()).isFalse();
    assertThat(count(name)).isZero();
  }

  @Test
  void shortPasswordStopsStartupWithoutLeakingIt() {
    String name = "op_boot_" + UUID.randomUUID().toString().substring(0, 8);

    assertThatThrownBy(() -> runner(true, name, "short-pw").bootstrap())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("short-pw");
    assertThat(count(name)).isZero();
    assertThat(new OperatorBootstrapProperties(true, name, PASSWORD).toString())
        .doesNotContain(PASSWORD);
  }

  private OperatorBootstrapRunner runner(boolean enabled, String name, String password) {
    return new OperatorBootstrapRunner(
        new OperatorBootstrapProperties(enabled, name, password), jdbc, passwordEncoder);
  }

  private int login(String name, String password) {
    return mvc.post()
        .uri("/api/platform/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"user_name\":\"%s\",\"password\":\"%s\"}".formatted(name, password))
        .exchange()
        .getResponse()
        .getStatus();
  }

  private String hashOf(String name) {
    return jdbc.sql("SELECT password_hash FROM platform.platform_operator WHERE user_name = ?")
        .param(name)
        .query(String.class)
        .single();
  }

  private long count(String name) {
    return jdbc.sql("SELECT count(*) FROM platform.platform_operator WHERE user_name = ?")
        .param(name)
        .query(Long.class)
        .single();
  }
}

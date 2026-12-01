package com.vulnops.support;

import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 통합 테스트용 로그인 → {@code Authorization} 헤더 값 */
public final class TestLogin {

  private TestLogin() {}

  public static String bearer(MockMvcTester mvc, String tenant, String user, String password) {
    MvcTestResult r =
        mvc.post()
            .uri("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"tenant\":\"%s\",\"user_name\":\"%s\",\"password\":\"%s\"}"
                    .formatted(tenant, user, password))
            .exchange();
    if (r.getResponse().getStatus() != 200) {
      throw new IllegalStateException("login failed: " + r.getResponse().getStatus());
    }
    try {
      return "Bearer "
          + JsonPath.read(r.getResponse().getContentAsString(), "$.result.access_token");
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}

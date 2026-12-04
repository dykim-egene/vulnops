package com.vulnops.platform.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.tenant.TenantKey;
import org.junit.jupiter.api.Test;

/** 컬럼 길이를 넘는 요청 값(임의 HTTP method 등)이 배치 INSERT 전체를 실패시키지 않도록 잘라 둔다. */
class ApiLogWriterEntryTest {

  @Test
  void methodAndClientIpAreTruncatedToColumnLength() {
    ApiLogWriter.Entry e =
        new ApiLogWriter.Entry(
            TenantKey.of("demo"),
            null,
            null,
            null,
            "table",
            "XXXXXXXXXXXXXXXXXXXX",
            "/api/v1/table/x?q=1",
            200,
            1,
            "x".repeat(100),
            "r");
    assertThat(e.method()).hasSize(10);
    assertThat(e.clientIp()).hasSize(45);
    assertThat(e.path()).isEqualTo("/api/v1/table/x");
  }
}

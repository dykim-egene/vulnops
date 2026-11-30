package com.vulnops.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 인수 조건: 테넌트 A 스키마에서 테넌트 B 스키마 테이블 조회 불가 (DB 사용자 권한 수준). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantIsolationTests extends AbstractIntegrationTest {

  private static final TenantKey A = TenantKey.of("iso_a");
  private static final TenantKey B = TenantKey.of("iso_b");

  @Autowired TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired JdbcClient jdbc;

  @BeforeAll
  void provision() {
    provisioner.provision(A, "Tenant A", "tenant-a-password");
    provisioner.provision(B, "Tenant B", "tenant-b-password");
  }

  @Test
  void tenantSeesOwnTablesUnqualified() {
    long users =
        tenantJdbc.inTenant(
            A, j -> j.sql("SELECT count(*) FROM sys_user").query(Long.class).single());
    assertThat(users).isEqualTo(1);
  }

  @Test
  void tenantCannotReadAnotherTenantSchema() {
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                A, j -> j.sql("SELECT count(*) FROM t_iso_b.sys_user").query(Long.class).single()))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("permission denied");
  }

  @Test
  void tenantCannotReadPlatformSchema() {
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                A,
                j ->
                    j.sql("SELECT count(*) FROM platform.platform_tenant")
                        .query(Long.class)
                        .single()))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("permission denied");
  }

  @Test
  void roleAndSearchPathAreResetAfterTransaction() {
    for (int i = 0; i < 20; i++) {
      tenantJdbc.inTenant(A, j -> j.sql("SELECT 1").query(Integer.class).single());
    }
    for (int i = 0; i < 20; i++) {
      assertThat(jdbc.sql("SELECT current_user").query(String.class).single())
          .doesNotStartWith("t_");
      assertThat(jdbc.sql("SHOW search_path").query(String.class).single())
          .doesNotContain("t_iso_a");
    }
  }
}

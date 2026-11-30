package com.vulnops.tenant;

import com.vulnops.common.SysIds;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** platform.platform_tenant 접근. platform 스키마는 레코드 엔진 대상이 아니다 (테넌트 데이터가 아님). */
@Repository
public class PlatformTenantRepository {

  private static final String COLUMNS =
      "sys_id, tenant_key, name, status, schema_name, created_on, updated_on";

  private final JdbcClient jdbc;

  public PlatformTenantRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<TenantRecord> find(TenantKey key) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM platform.platform_tenant WHERE tenant_key = ?")
        .param(key.value())
        .query(PlatformTenantRepository::map)
        .optional();
  }

  public List<TenantRecord> findByStatus(TenantStatus status) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM platform.platform_tenant WHERE status = ? ORDER BY tenant_key")
        .param(status.dbValue())
        .query(PlatformTenantRepository::map)
        .list();
  }

  /** 없으면 provisioning 상태로 등록한다. 이미 있으면 아무것도 하지 않는다. */
  public void insertIfAbsent(TenantKey key, String name) {
    jdbc.sql(
            """
            INSERT INTO platform.platform_tenant (sys_id, tenant_key, name, status, schema_name)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (tenant_key) DO NOTHING
            """)
        .param(SysIds.newId())
        .param(key.value())
        .param(name)
        .param(TenantStatus.PROVISIONING.dbValue())
        .param(key.schemaName())
        .update();
  }

  public void updateStatus(TenantKey key, TenantStatus status, String lastError) {
    jdbc.sql(
            """
            UPDATE platform.platform_tenant
               SET status = ?, last_error = ?, updated_on = now()
             WHERE tenant_key = ?
            """)
        .param(status.dbValue())
        .param(lastError)
        .param(key.value())
        .update();
  }

  private static TenantRecord map(ResultSet rs, int row) throws SQLException {
    return new TenantRecord(
        rs.getObject("sys_id", java.util.UUID.class),
        rs.getString("tenant_key"),
        rs.getString("name"),
        TenantStatus.fromDb(rs.getString("status")),
        rs.getString("schema_name"),
        rs.getObject("created_on", OffsetDateTime.class),
        rs.getObject("updated_on", OffsetDateTime.class));
  }
}

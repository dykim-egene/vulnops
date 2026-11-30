package com.vulnops.tenant;

import org.flywaydb.core.Flyway;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

/**
 * 테넌트 스키마에 코어 sys_ 마이그레이션({@code db/migration/tenant})을 실행한다.
 *
 * <p>Flyway는 테넌트 롤로 실행한다({@code SET ROLE}). 롤이 설정된 커넥션이 풀로 돌아가지 않도록 풀이 아닌 전용 커넥션을 쓰고 사용 후 닫는다.
 */
@Component
public class TenantSchemaMigrator {

  static final String LOCATION = "classpath:db/migration/tenant";

  private final JdbcConnectionDetails connection;

  public TenantSchemaMigrator(JdbcConnectionDetails connection) {
    this.connection = connection;
  }

  public void migrate(TenantKey key) {
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(
            connection.getJdbcUrl(), connection.getUsername(), connection.getPassword());
    Flyway.configure()
        .dataSource(dataSource)
        .schemas(key.schemaName())
        .defaultSchema(key.schemaName())
        .createSchemas(false)
        .locations(LOCATION)
        .initSql("SET ROLE \"" + key.roleName() + "\"")
        .load()
        .migrate();
  }
}

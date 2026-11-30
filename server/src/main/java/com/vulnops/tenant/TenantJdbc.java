package com.vulnops.tenant;

import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 테넌트 컨텍스트에서 SQL을 실행한다.
 *
 * <p>트랜잭션 안에서 {@code role}과 {@code search_path}를 {@code SET LOCAL}과 같은 범위({@code set_config(...,
 * true)})로 바꾸므로, 커밋·롤백 시 자동으로 원래 값으로 돌아간다. 커넥션이 다른 테넌트 설정을 단 채 풀로 돌아가지 않는다.
 *
 * <p>테넌트는 호출자가 넘긴 {@link TenantKey}로만 정해진다. M2부터는 JWT에서 꺼낸 값만 넘긴다 (security.md).
 */
@Component
public class TenantJdbc {

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;

  public TenantJdbc(JdbcClient jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  public <T> T inTenant(TenantKey key, Function<JdbcClient, T> work) {
    return tx.execute(status -> {
      jdbc.sql("SELECT set_config('role', ?, true), set_config('search_path', ?, true)")
          .param(key.roleName())
          .param(key.quotedSchema())
          .query()
          .listOfRows();
      return work.apply(jdbc);
    });
  }
}

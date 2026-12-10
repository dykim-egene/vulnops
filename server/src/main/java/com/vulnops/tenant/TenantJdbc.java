package com.vulnops.tenant;

import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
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
  private final TransactionTemplate newTx;
  private final TransactionTemplate nestedTx;

  public TenantJdbc(JdbcClient jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.newTx = new TransactionTemplate(tx.getTransactionManager());
    this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.nestedTx = new TransactionTemplate(tx.getTransactionManager());
    this.nestedTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
  }

  public <T> T inTenant(TenantKey key, Function<JdbcClient, T> work) {
    return run(tx, key, work);
  }

  /** 바깥 트랜잭션과 독립된 새 트랜잭션 (별도 커넥션). 바깥이 롤백돼도 남아야 하는 운영 로그(syslog) 전용 — 레코드 데이터 쓰기에 쓰지 않는다. */
  public <T> T inNewTenantTransaction(TenantKey key, Function<JdbcClient, T> work) {
    return run(newTx, key, work);
  }

  /**
   * 바깥 트랜잭션 안의 savepoint. 예외가 나면 이 안의 변경만 되돌리고 예외를 다시 던진다 (워크플로우 스텝 하나의 실패, P-13 §14.1). 바깥 트랜잭션이
   * 없으면 새 트랜잭션이다.
   */
  public <T> T inSavepoint(TenantKey key, Function<JdbcClient, T> work) {
    return run(nestedTx, key, work);
  }

  /** 끝나면 항상 롤백하는 새 트랜잭션 (워크플로우 모의 실행, P-13 §10). 결과는 이 안에서 다 읽어서 돌려줘야 한다. */
  public <T> T inRolledBackTransaction(TenantKey key, Function<JdbcClient, T> work) {
    return newTx.execute(status -> {
      status.setRollbackOnly();
      jdbc.sql("SELECT set_config('role', ?, true), set_config('search_path', ?, true)")
          .param(key.roleName())
          .param(key.quotedSchema())
          .query()
          .listOfRows();
      return work.apply(jdbc);
    });
  }

  private <T> T run(TransactionTemplate template, TenantKey key, Function<JdbcClient, T> work) {
    return template.execute(status -> {
      jdbc.sql("SELECT set_config('role', ?, true), set_config('search_path', ?, true)")
          .param(key.roleName())
          .param(key.quotedSchema())
          .query()
          .listOfRows();
      return work.apply(jdbc);
    });
  }
}

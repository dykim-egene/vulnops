package com.vulnops.platform.record.pipeline;

import com.vulnops.tenant.TenantKey;

/**
 * 쓰기 경로 8단계(커밋 후): 특정 테이블이 바뀐 트랜잭션이 커밋되면 호출된다. Role·ACL 등 테넌트별 메모리 캐시 무효화용. 한 트랜잭션에서 같은 리스너·테넌트는 한
 * 번만 호출된다. 롤백되면 호출되지 않는다.
 */
public interface RecordCommitListener {

  boolean supports(String table);

  void afterCommit(TenantKey tenant);
}

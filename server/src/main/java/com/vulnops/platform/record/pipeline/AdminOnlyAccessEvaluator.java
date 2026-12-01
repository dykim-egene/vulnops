package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import org.springframework.stereotype.Component;

/**
 * M2 임시 ACL (P-03 §5): system 컨텍스트와 {@code admin} Role만 허용한다. baseline ACL {@code *.*}=admin과 같은
 * 결과. M3에서 P-05 ACL 엔진으로 교체한다.
 */
@Component
public class AdminOnlyAccessEvaluator implements AccessEvaluator {

  public static final String ADMIN = "admin";

  @Override
  public boolean canAccess(
      RecordContext ctx, TableMeta table, Operation operation, RecordData record) {
    return ctx.system() || ctx.hasRole(ADMIN);
  }
}

package com.vulnops.tenant;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 새 테넌트의 초기 admin 사용자. 테넌트마다 비밀번호가 다르므로 baseline 패키지가 아니라 프로비저닝 단계에서 만든다.
 *
 * <p>레코드 엔진(system 컨텍스트, 작성자 {@value #CREATED_BY})으로 쓴다 (P-03 §9). 비밀번호 해시는 레코드 엔진이 만든다.
 */
@Component
public class TenantAdminInitializer {

  static final String ADMIN_USER = "admin";
  static final String CREATED_BY = "system:provisioner";

  private final TenantJdbc tenantJdbc;
  private final RecordService records;

  public TenantAdminInitializer(TenantJdbc tenantJdbc, RecordService records) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
  }

  /** admin이 없을 때만 만든다. 있으면 비밀번호를 바꾸지 않는다. */
  public boolean ensureAdmin(TenantKey key, String rawPassword) {
    RecordContext ctx = RecordContext.system(key, CREATED_BY);
    return Boolean.TRUE.equals(
        tenantJdbc.inTenant(
            key,
            jdbc -> {
              if (records.count(ctx, "sys_user", EncodedQuery.parse("user_name=" + ADMIN_USER))
                  > 0) {
                return false;
              }
              if (rawPassword == null || rawPassword.isBlank()) {
                throw new IllegalArgumentException("admin password is required");
              }
              Map<String, Object> user = new LinkedHashMap<>();
              user.put("user_name", ADMIN_USER);
              user.put("name", "System Administrator");
              user.put("password_hash", rawPassword);
              RecordData saved = records.insert(ctx, "sys_user", user);

              Map<String, Object> hasRole = new LinkedHashMap<>();
              hasRole.put("user", saved.sysId().toString());
              hasRole.put("role", roleId(ctx, "admin"));
              records.insert(ctx, "sys_user_has_role", hasRole);
              return true;
            }));
  }

  private String roleId(RecordContext ctx, String name) {
    return records
        .query(ctx, "sys_user_role", EncodedQuery.parse("name=" + name), 1, 0, DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst()
        .map(r -> r.sysId().toString())
        .orElseThrow(() -> new IllegalStateException("baseline role missing: " + name));
  }
}

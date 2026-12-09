package com.vulnops.tenant;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.updateset.DefaultUpdateSets;
import com.vulnops.platform.updateset.pkg.PackageApplyResult;
import com.vulnops.platform.updateset.pkg.PackageLoader;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 테넌트 프로비저닝 (P-01 §2.3): 등록 → DB 롤·스키마 → 코어 마이그레이션 → baseline 패키지 → 초기 admin → active.
 *
 * <p>단계마다 멱등이라 실패(failed)한 테넌트는 같은 요청으로 다시 시도할 수 있다. 각 단계는 자기 트랜잭션을 쓴다(테넌트 롤로 전환된 트랜잭션에서는 platform
 * 스키마에 접근할 수 없으므로 하나로 묶지 않는다).
 */
@Service
public class TenantProvisioner {

  private static final Logger log = LoggerFactory.getLogger(TenantProvisioner.class);

  private final PlatformTenantRepository tenants;
  private final TenantDatabase database;
  private final TenantSchemaMigrator migrator;
  private final PackageLoader packageLoader;
  private final TenantAdminInitializer adminInitializer;
  private final DefaultUpdateSets defaultUpdateSets;

  public TenantProvisioner(
      PlatformTenantRepository tenants,
      TenantDatabase database,
      TenantSchemaMigrator migrator,
      PackageLoader packageLoader,
      TenantAdminInitializer adminInitializer,
      DefaultUpdateSets defaultUpdateSets) {
    this.tenants = tenants;
    this.database = database;
    this.migrator = migrator;
    this.packageLoader = packageLoader;
    this.adminInitializer = adminInitializer;
    this.defaultUpdateSets = defaultUpdateSets;
  }

  public TenantRecord provision(TenantKey key, String name, String adminPassword) {
    Optional<TenantRecord> existing = tenants.find(key);
    // 이미 등록된 키(실패 후 재시도)는 이전 규칙을 따른다 (P-04 §11.5)
    if (existing.isEmpty() && !TenantKey.usableInAddress(key.value())) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "INVALID_TENANT_KEY",
          Msg.of("server.tenant.invalidKey", key.value()));
    }
    existing
        .filter(t -> t.status() == TenantStatus.ACTIVE || t.status() == TenantStatus.SUSPENDED)
        .ifPresent(t -> {
          throw new TenantAlreadyExistsException(key);
        });
    tenants.insertIfAbsent(key, name);
    log.info("Provisioning tenant {}", key);
    try {
      database.ensureRoleAndSchema(key);
      migrator.migrate(key);
      packageLoader.applyAll(key);
      defaultUpdateSets.ensure(key);
      adminInitializer.ensureAdmin(key, adminPassword);
      tenants.updateStatus(key, TenantStatus.ACTIVE, null);
    } catch (RuntimeException e) {
      tenants.updateStatus(key, TenantStatus.FAILED, summarize(e));
      log.error("Provisioning tenant {} failed: {}", key, e.getClass().getSimpleName());
      throw e;
    }
    log.info("Tenant {} is active", key);
    return tenants.find(key).orElseThrow();
  }

  /** 기존 테넌트 업그레이드: 새 코어 마이그레이션과 변경된 패키지를 적용한다. */
  public List<PackageApplyResult> upgrade(TenantKey key) {
    TenantRecord tenant = tenants.find(key).orElseThrow(() -> new TenantNotFoundException(key));
    if (tenant.status() != TenantStatus.ACTIVE) {
      throw new IllegalStateException("tenant is not active: " + key);
    }
    migrator.migrate(key);
    List<PackageApplyResult> results = packageLoader.applyAll(key);
    defaultUpdateSets.ensure(key);
    results.stream()
        .filter(r -> !r.skipped().isEmpty())
        .forEach(r ->
            log.warn(
                "Tenant {}: package {} skipped {} tenant-modified record(s)",
                key,
                r.packageName(),
                r.skipped().size()));
    return results;
  }

  private static String summarize(RuntimeException e) {
    String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
    return msg.length() > 1000 ? msg.substring(0, 1000) : msg;
  }
}

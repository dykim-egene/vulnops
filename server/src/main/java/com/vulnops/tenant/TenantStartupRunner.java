package com.vulnops.tenant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 기동 시: active 테넌트 업그레이드 → (설정 시) 기본 테넌트 프로비저닝. 실패하면 기동을 중단한다. */
@Component
public class TenantStartupRunner implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(TenantStartupRunner.class);

  private final TenantProperties properties;
  private final PlatformTenantRepository tenants;
  private final TenantProvisioner provisioner;

  public TenantStartupRunner(
      TenantProperties properties,
      PlatformTenantRepository tenants,
      TenantProvisioner provisioner) {
    this.properties = properties;
    this.tenants = tenants;
    this.provisioner = provisioner;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (properties.upgradeOnStartup()) {
      for (TenantRecord tenant : tenants.findByStatus(TenantStatus.ACTIVE)) {
        provisioner.upgrade(tenant.key());
      }
    }
    TenantProperties.DefaultTenant dt = properties.defaultTenant();
    if (dt.enabled()) {
      TenantKey key = TenantKey.of(dt.key());
      boolean active = tenants.find(key).map(t -> t.status() == TenantStatus.ACTIVE).orElse(false);
      if (!active) {
        if (dt.adminPassword() == null || dt.adminPassword().isBlank()) {
          throw new IllegalStateException(
              "VULNOPS_BOOTSTRAP_ADMIN_PASSWORD is required to provision the default tenant");
        }
        log.info("Provisioning default tenant {}", key);
        provisioner.provision(key, dt.name() == null ? dt.key() : dt.name(), dt.adminPassword());
      }
    }
  }
}

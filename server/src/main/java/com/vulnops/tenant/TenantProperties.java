package com.vulnops.tenant;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param upgradeOnStartup 기동 시 active 테넌트 전부에 코어 마이그레이션·패키지 적용
 * @param defaultTenant 기본 테넌트 자동 프로비저닝 (local 프로필에서 demo)
 */
@ConfigurationProperties("vulnops.tenants")
public record TenantProperties(boolean upgradeOnStartup, DefaultTenant defaultTenant) {

  public TenantProperties {
    defaultTenant =
        defaultTenant == null ? new DefaultTenant(false, null, null, null) : defaultTenant;
  }

  public record DefaultTenant(boolean enabled, String key, String name, String adminPassword) {

    @Override
    public String toString() {
      return "DefaultTenant[enabled=" + enabled + ", key=" + key + ", name=" + name + "]";
    }
  }
}

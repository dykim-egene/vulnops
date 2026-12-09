package com.vulnops.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** P-04 §11.1·§11.2: 환경 도메인 형식과 주소 해석 */
class TenantSiteTest {

  private final TenantSite site = new TenantSite(new SiteProperties("vulnops.example", null));

  @AfterEach
  void clear() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void readsTheCustomerFromTheAddress() {
    assertThat(site.tenantOf("acme.vulnops.example")).contains("acme");
    assertThat(site.tenantOf("ACME.VulnOps.Example")).contains("acme");
    assertThat(site.hostOf(TenantKey.of("acme"))).contains("acme.vulnops.example");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "vulnops.example",
        ".vulnops.example",
        "acme.dev.vulnops.example",
        "dev.vulnops.example",
        "ops-prod1.vulnops.example",
        "old_key.vulnops.example",
        "acmevulnops.example",
        "acme.vulnops.example.evil.example",
        "acme.vulnops.example.",
        "127.0.0.1",
        "localhost"
      })
  void otherHostsAreNotCustomerAddresses(String host) {
    assertThat(site.tenantOf(host)).isEmpty();
  }

  @Test
  void comparesTheCurrentRequestAndRejectsWhenThereIsNone() {
    assertThat(site.allowsCurrentRequest("acme")).isFalse();
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setServerName("acme.vulnops.example");
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    assertThat(site.allowsCurrentRequest("acme")).isTrue();
    assertThat(site.allowsCurrentRequest("other")).isFalse();
    assertThat(site.allowsCurrentRequest(null)).isFalse();
  }

  @Test
  void withoutBaseDomainNothingIsChecked() {
    for (String empty : new String[] {null, "", " "}) {
      TenantSite off = new TenantSite(new SiteProperties(empty, null));
      assertThat(off.enabled()).isFalse();
      assertThat(off.tenantOf("acme.vulnops.example")).isEmpty();
      assertThat(off.hostOf(TenantKey.of("acme"))).isEmpty();
      assertThat(off.allowsCurrentRequest("acme")).isTrue();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "vulnops.example", "dev.vulnops.example", "my-site.co.kr"})
  void validBaseDomains(String domain) {
    assertThat(new SiteProperties(domain, null).baseDomain()).isEqualTo(domain);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://vulnops.example",
        "vulnops.example:443",
        "vulnops.example/",
        "*.vulnops.example",
        ".vulnops.example",
        "vulnops.example.",
        "VulnOps.example",
        "10.0.0.1",
        "a..b"
      })
  void invalidBaseDomainsStopStartup(String domain) {
    assertThatThrownBy(() -> new SiteProperties(domain, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

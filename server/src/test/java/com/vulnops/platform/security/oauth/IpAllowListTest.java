package com.vulnops.platform.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class IpAllowListTest {

  @Test
  void emptyAllowsEverything() {
    assertThat(IpAllowList.parse(null).allows("203.0.113.5")).isTrue();
    assertThat(IpAllowList.parse(" , ").isEmpty()).isTrue();
  }

  @Test
  void ipv4AndIpv6Cidr() {
    IpAllowList list = IpAllowList.parse("10.0.0.0/8, 192.168.1.7, 2001:db8::/32, 172.16.0.0/12");
    assertThat(list.allows("10.255.1.2")).isTrue();
    assertThat(list.allows("11.0.0.1")).isFalse();
    assertThat(list.allows("192.168.1.7")).isTrue();
    assertThat(list.allows("192.168.1.8")).isFalse();
    assertThat(list.allows("172.31.255.255")).isTrue();
    assertThat(list.allows("172.32.0.0")).isFalse();
    assertThat(list.allows("2001:db8:1::5")).isTrue();
    assertThat(list.allows("2001:db9::1")).isFalse();
    assertThat(list.allows("not-an-ip")).isFalse();
    assertThat(IpAllowList.parse("0.0.0.0/0").allows("8.8.8.8")).isTrue();
  }

  @Test
  void rejectsHostnamesAndBadPrefixesWithoutDnsLookup() {
    for (String bad :
        new String[] {"example.com", "10.0.0.0/33", "10.0.0.256", "::1/129", "1.2.3/8", "a.b"}) {
      assertThatThrownBy(() -> IpAllowList.parse(bad))
          .as(bad)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void storedInvalidValueFailsClosed() {
    IpAllowList list = IpAllowList.parseStored("example.com");
    assertThat(list.isEmpty()).isFalse();
    assertThat(list.allows("127.0.0.1")).isFalse();
  }
}

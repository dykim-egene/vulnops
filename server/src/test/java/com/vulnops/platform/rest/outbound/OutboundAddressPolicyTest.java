package com.vulnops.platform.rest.outbound;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** P-10 §6.5 SSRF: allowlist 매칭과 차단 IP 대역. */
class OutboundAddressPolicyTest {

  @Test
  void emptyAllowlistBlocksEverything() {
    assertThat(OutboundAddressPolicy.hostAllowed("api.example.com", "")).isFalse();
    assertThat(OutboundAddressPolicy.hostAllowed("api.example.com", null)).isFalse();
    assertThat(OutboundAddressPolicy.hostAllowed("api.example.com", " , ")).isFalse();
  }

  @Test
  void exactAndWildcardSubdomainMatching() {
    String list = "api.example.com, *.nvd.test";
    assertThat(OutboundAddressPolicy.hostAllowed("API.example.com.", list)).isTrue();
    assertThat(OutboundAddressPolicy.hostAllowed("evil-api.example.com", list)).isFalse();
    assertThat(OutboundAddressPolicy.hostAllowed("example.com", list)).isFalse();
    assertThat(OutboundAddressPolicy.hostAllowed("services.nvd.test", list)).isTrue();
    assertThat(OutboundAddressPolicy.hostAllowed("nvd.test", list)).isFalse();
    assertThat(OutboundAddressPolicy.hostAllowed("nvd.test.evil.com", list)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "127.0.0.1",
        "10.1.2.3",
        "172.16.0.1",
        "172.31.255.255",
        "192.168.1.1",
        "169.254.169.254",
        "100.64.0.1",
        "0.0.0.0",
        "224.0.0.1",
        "255.255.255.255",
        "::1",
        "::",
        "fe80::1",
        "fd00:ec2::254",
        "fc00::1",
        "::ffff:127.0.0.1",
        "::ffff:169.254.169.254",
        "64:ff9b::a9fe:a9fe",
        "2002:7f00:1::1",
        "ff02::1",
        "64:ff9b:1::a9fe:a9fe",
        "::ffff:0:a9fe:a9fe",
        "100::1"
      })
  void blocksInternalAddresses(String ip) throws Exception {
    assertThat(OutboundAddressPolicy.blocked(InetAddress.getByName(ip))).as(ip).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700::1111"})
  void allowsPublicAddresses(String ip) throws Exception {
    assertThat(OutboundAddressPolicy.blocked(InetAddress.getByName(ip))).as(ip).isFalse();
  }
}

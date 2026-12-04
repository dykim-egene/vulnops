package com.vulnops.platform.rest.outbound;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * SSRF 차단 규칙 (P-10 §6.5): 허용 호스트 목록 매칭과 차단 IP 대역. 호스트 이름 검사(allowlist)는 테넌트 속성, IP 검사는 연결 직전 DNS 해석
 * 결과에 적용한다 ({@link OutboundHttpService}).
 */
public final class OutboundAddressPolicy {

  private OutboundAddressPolicy() {}

  /**
   * @param allowlist 쉼표 구분. {@code api.example.com}(정확 일치) 또는 {@code *.example.com}(하위 도메인만). 빈 값 =
   *     모두 차단
   */
  public static boolean hostAllowed(String host, String allowlist) {
    if (host == null || host.isEmpty() || allowlist == null || allowlist.isBlank()) {
      return false;
    }
    String h = normalize(host);
    for (String raw : allowlist.split(",")) {
      String entry = normalize(raw.trim());
      if (entry.isEmpty()) {
        continue;
      }
      if (entry.startsWith("*.")) {
        String suffix = entry.substring(1); // ".example.com"
        if (h.length() > suffix.length() && h.endsWith(suffix)) {
          return true;
        }
      } else if (h.equals(entry)) {
        return true;
      }
    }
    return false;
  }

  private static String normalize(String host) {
    String h = host.toLowerCase(Locale.ROOT);
    if (h.startsWith("[") && h.endsWith("]")) {
      h = h.substring(1, h.length() - 1);
    }
    while (h.endsWith(".")) {
      h = h.substring(0, h.length() - 1);
    }
    return h;
  }

  /** 루프백·사설·링크로컬(메타데이터)·CGNAT·예약·멀티캐스트 등 외부 API가 아닌 주소 */
  public static boolean blocked(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) {
      return true;
    }
    byte[] b = address.getAddress();
    if (address instanceof Inet4Address) {
      return blockedV4(b);
    }
    if (address instanceof Inet6Address) {
      return blockedV6(b);
    }
    return true;
  }

  private static boolean blockedV4(byte[] b) {
    int a0 = b[0] & 0xff;
    int a1 = b[1] & 0xff;
    return a0 == 0 // 0.0.0.0/8
        || a0 == 10
        || a0 == 127
        || (a0 == 100 && (a1 & 0xc0) == 64) // 100.64.0.0/10 CGNAT
        || (a0 == 169 && a1 == 254) // 링크로컬·메타데이터
        || (a0 == 172 && (a1 & 0xf0) == 16)
        || (a0 == 192 && a1 == 168)
        || (a0 == 192 && a1 == 0 && (b[2] & 0xff) == 0) // 192.0.0.0/24
        || (a0 == 192 && a1 == 0 && (b[2] & 0xff) == 2) // TEST-NET-1
        || (a0 == 198 && (a1 & 0xfe) == 18) // 198.18.0.0/15 벤치마크
        || (a0 == 198 && a1 == 51 && (b[2] & 0xff) == 100) // TEST-NET-2
        || (a0 == 203 && a1 == 0 && (b[2] & 0xff) == 113) // TEST-NET-3
        || a0 >= 224; // 멀티캐스트·예약·브로드캐스트
  }

  private static final List<byte[]> V6_EMBEDDED_V4_PREFIXES =
      List.of(
          // ::ffff:0:0/96 IPv4-mapped (Inet6Address로 오는 경우), ::/96 IPv4-compatible
          new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff},
          new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
          // ::ffff:0:0:0/96 SIIT (RFC 6052 이전 IPv4-translated)
          new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 0, 0},
          // 64:ff9b::/96 NAT64
          new byte[] {0, 0x64, (byte) 0xff, (byte) 0x9b, 0, 0, 0, 0, 0, 0, 0, 0});

  private static boolean blockedV6(byte[] b) {
    for (byte[] prefix : V6_EMBEDDED_V4_PREFIXES) {
      if (Arrays.equals(b, 0, 12, prefix, 0, 12)) {
        // 안에 든 IPv4가 차단 대역이면 차단. ::/96 안의 ::, ::1은 0.0.0.x라 차단된다
        return blockedV4(Arrays.copyOfRange(b, 12, 16));
      }
    }
    int b0 = b[0] & 0xff;
    int b1 = b[1] & 0xff;
    // 64:ff9b:1::/48 로컬 NAT64 (RFC 8215) — 안의 IPv4 위치가 정해져 있지 않아 대역 전체를 막는다
    if (b0 == 0
        && b1 == 0x64
        && (b[2] & 0xff) == 0xff
        && (b[3] & 0xff) == 0x9b
        && b[4] == 0
        && b[5] == 1) {
      return true;
    }
    // 100::/64 discard-only
    if (b0 == 0x01 && b1 == 0 && Arrays.equals(b, 2, 8, new byte[6], 0, 6)) {
      return true;
    }
    return (b0 & 0xfe) == 0xfc // fc00::/7 ULA (AWS fd00:ec2::254 포함)
        || (b0 == 0xfe && (b1 & 0xc0) == 0x80) // fe80::/10
        || (b0 == 0xfe && (b1 & 0xc0) == 0xc0) // fec0::/10 (폐기된 site-local)
        || b0 == 0xff // 멀티캐스트
        || (b0 == 0x20
            && b1 == 0x01
            && (b[2] & 0xff) == 0x0d
            && (b[3] & 0xff) == 0xb8) // 2001:db8::/32 문서용
        || (b0 == 0x20 && b1 == 0x02) // 2002::/16 6to4 (안의 IPv4 우회 방지)
        || (b0 == 0x20 && b1 == 0x01 && b[2] == 0 && b[3] == 0); // 2001::/32 Teredo
  }
}

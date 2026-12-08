package com.vulnops.platform.security.oauth;

import com.vulnops.common.InvalidValueException;
import com.vulnops.common.Msg;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * OAuth 클라이언트 허용 IP 목록 (P-10 §5.2 {@code allowed_ips}): IPv4/IPv6 CIDR 또는 단일 주소를 쉼표로 구분. 빈 목록은 제한
 * 없음.
 *
 * <p>주소 문자열은 리터럴 형식을 먼저 확인한 뒤에만 {@link InetAddress}로 바꾼다 (형식이 틀린 값으로 DNS 조회가 일어나지 않도록).
 */
public final class IpAllowList {

  public static final IpAllowList ANY = new IpAllowList(List.of());

  static final int MAX_ENTRIES = 50;

  private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
  private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]*:[0-9a-fA-F:.]*");

  private final List<Block> blocks;

  private IpAllowList(List<Block> blocks) {
    this.blocks = List.copyOf(blocks);
  }

  /**
   * @throws IllegalArgumentException 형식 오류 (메시지는 사용자에게 보여도 되는 문장)
   */
  public static IpAllowList parse(String spec) {
    if (spec == null || spec.isBlank()) {
      return ANY;
    }
    List<Block> blocks = new ArrayList<>();
    for (String raw : spec.split(",")) {
      String entry = raw.trim();
      if (entry.isEmpty()) {
        continue;
      }
      if (blocks.size() >= MAX_ENTRIES) {
        throw new InvalidValueException(Msg.of("server.oauth.ip.max", MAX_ENTRIES));
      }
      blocks.add(block(entry));
    }
    return new IpAllowList(blocks);
  }

  /** 저장 값이 이미 검증됐다고 보고 읽는다. 형식 오류면 아무 주소도 허용하지 않는다 (fail closed). */
  public static IpAllowList parseStored(String spec) {
    try {
      return parse(spec);
    } catch (IllegalArgumentException e) {
      return new IpAllowList(List.of(new Block(new byte[0], 0)));
    }
  }

  public boolean isEmpty() {
    return blocks.isEmpty();
  }

  public boolean allows(String ip) {
    if (blocks.isEmpty()) {
      return true;
    }
    Optional<byte[]> address = literal(ip);
    return address.isPresent() && blocks.stream().anyMatch(b -> b.contains(address.get()));
  }

  private static Block block(String entry) {
    int slash = entry.indexOf('/');
    String host = slash < 0 ? entry : entry.substring(0, slash);
    byte[] address =
        literal(host)
            .orElseThrow(() -> new InvalidValueException(Msg.of("server.oauth.ip.format", entry)));
    int bits = address.length * 8;
    int prefix = bits;
    if (slash >= 0) {
      try {
        prefix = Integer.parseInt(entry.substring(slash + 1));
      } catch (NumberFormatException e) {
        throw new InvalidValueException(Msg.of("server.oauth.ip.prefixNumber", entry));
      }
      if (prefix < 0 || prefix > bits) {
        throw new InvalidValueException(Msg.of("server.oauth.ip.prefixRange", bits, entry));
      }
    }
    return new Block(address, prefix);
  }

  /** IPv4 점 표기 또는 IPv6 리터럴만 받는다. IPv4-mapped IPv6는 IPv4로 바뀐다. */
  static Optional<byte[]> literal(String s) {
    if (s == null || s.isEmpty() || s.length() > 45) {
      return Optional.empty();
    }
    if (IPV4.matcher(s).matches()) {
      for (String octet : s.split("\\.")) {
        if (Integer.parseInt(octet) > 255) {
          return Optional.empty();
        }
      }
    } else if (!IPV6.matcher(s).matches()) {
      return Optional.empty();
    }
    try {
      return Optional.of(InetAddress.getByName(s).getAddress());
    } catch (UnknownHostException e) {
      return Optional.empty();
    }
  }

  private record Block(byte[] network, int prefix) {

    boolean contains(byte[] address) {
      if (address.length != network.length || network.length == 0) {
        return false;
      }
      int full = prefix / 8;
      for (int i = 0; i < full; i++) {
        if (address[i] != network[i]) {
          return false;
        }
      }
      int rest = prefix % 8;
      if (rest == 0) {
        return true;
      }
      int mask = 0xff << (8 - rest) & 0xff;
      return (address[full] & mask) == (network[full] & mask);
    }
  }
}

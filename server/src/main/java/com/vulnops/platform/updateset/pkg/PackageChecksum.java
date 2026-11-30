package com.vulnops.platform.updateset.pkg;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 패키지 체크섬: {@code manifest.checksum}을 뺀 문서를 정규화(객체 키 정렬, 공백 없음)한 JSON의 SHA-256.
 *
 * <p>파일 서식(들여쓰기·키 순서)과 무관하게 같은 내용이면 같은 값이다. 형식: {@code sha256:<hex>}.
 *
 * <p>앱의 JsonMapper 설정(null 생략 등)에 영향받지 않도록 기본 설정의 전용 mapper로 직렬화한다.
 */
public final class PackageChecksum {

  public static final String PREFIX = "sha256:";

  /** 패키지 전용 mapper (기본 설정). 읽기·체크섬 모두 이 설정을 쓴다. */
  static final JsonMapper MAPPER = JsonMapper.builder().build();

  private PackageChecksum() {}

  public static String compute(JsonNode document) {
    JsonNode copy = document.deepCopy();
    if (copy.get("manifest") instanceof ObjectNode manifest) {
      manifest.remove("checksum");
    }
    String canonical = MAPPER.writeValueAsString(canonicalize(copy));
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      return PREFIX + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static JsonNode canonicalize(JsonNode node) {
    if (node instanceof ObjectNode object) {
      Map<String, JsonNode> sorted = new TreeMap<>();
      for (Map.Entry<String, JsonNode> e : object.properties()) {
        sorted.put(e.getKey(), canonicalize(e.getValue()));
      }
      ObjectNode out = JsonNodeFactory.instance.objectNode();
      sorted.forEach(out::set);
      return out;
    }
    if (node instanceof ArrayNode array) {
      ArrayNode out = JsonNodeFactory.instance.arrayNode();
      array.forEach(n -> out.add(canonicalize(n)));
      return out;
    }
    return node;
  }
}

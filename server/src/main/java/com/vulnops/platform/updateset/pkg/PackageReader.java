package com.vulnops.platform.updateset.pkg;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 패키지 JSON 파싱 + 체크섬 검증. 체크섬이 맞지 않으면 어떤 것도 적용하지 않는다 (security.md 메타데이터·이관).
 *
 * <p>웹 API용 JsonMapper(Boot 설정)가 아니라 패키지 전용 mapper를 쓴다. 설정에 따라 트리가 달라지면 체크섬이 깨진다.
 */
@Component
public class PackageReader {

  private final JsonMapper mapper = PackageChecksum.MAPPER;

  public PackageDocument read(InputStream in, String source) {
    JsonNode tree;
    try (in) {
      tree = mapper.readTree(in);
    } catch (IOException | JacksonException e) {
      throw new PackageIntegrityException("package is not valid JSON: " + source);
    }
    return read(tree, source);
  }

  public PackageDocument read(JsonNode tree, String source) {
    JsonNode declared = tree.path("manifest").path("checksum");
    String expected = PackageChecksum.compute(tree);
    if (!declared.isString() || !expected.equals(declared.asString())) {
      throw new PackageIntegrityException("package checksum mismatch: " + source);
    }
    PackageDocument doc;
    try {
      doc = mapper.treeToValue(tree, PackageDocument.class);
    } catch (JacksonException e) {
      throw new PackageIntegrityException("package format is invalid: " + source);
    }
    validate(doc, source);
    return doc;
  }

  private static void validate(PackageDocument doc, String source) {
    PackageManifest m = doc.manifest();
    if (m == null || isBlank(m.name()) || isBlank(m.scope()) || isBlank(m.version())) {
      throw new PackageIntegrityException("package manifest is incomplete: " + source);
    }
    for (PackageEntry e : doc.entries()) {
      if (isBlank(e.table()) || e.sysId() == null || e.payload() == null) {
        throw new PackageIntegrityException("package entry is incomplete: " + source);
      }
      if (!PackageEntry.INSERT_OR_UPDATE.equals(e.action())
          && !PackageEntry.DELETE.equals(e.action())) {
        throw new PackageIntegrityException("unknown entry action in " + source);
      }
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}

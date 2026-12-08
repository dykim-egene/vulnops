package com.vulnops.platform.updateset.pkg;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 개발 도구 ({@code ./gradlew packageChecksum}): 패키지 JSON의 entries를 table → sysId 순으로 정렬하고 (diff 안정성,
 * db-schema.md) manifest.checksum을 다시 계산해 덮어쓴다. 인자는 패키지 폴더들. 런타임에는 쓰지 않는다.
 */
public final class PackageChecksumTool {

  private PackageChecksumTool() {}

  public static void main(String[] args) throws IOException {
    JsonMapper mapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
    for (String dir : args) {
      try (Stream<Path> files = Files.list(Path.of(dir))) {
        for (Path file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
          JsonNode root = mapper.readTree(file.toFile());
          ArrayNode entries = (ArrayNode) root.get("entries");
          List<JsonNode> sorted = new ArrayList<>();
          entries.forEach(sorted::add);
          sorted.sort(
              Comparator.comparing((JsonNode e) -> e.path("table").asString())
                  .thenComparing(e -> e.path("sysId").asString()));
          entries.removeAll();
          sorted.forEach(entries::add);
          String checksum = PackageChecksum.compute(root);
          ((ObjectNode) root.get("manifest")).put("checksum", checksum);
          Files.writeString(
              file,
              mapper.writeValueAsString(root) + System.lineSeparator(),
              StandardCharsets.UTF_8);
          System.out.println(file.getFileName() + " " + checksum);
        }
      }
    }
  }
}

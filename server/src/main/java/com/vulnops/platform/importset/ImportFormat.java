package com.vulnops.platform.importset;

import com.vulnops.platform.record.RecordData;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 파일을 읽는 방법 ({@code sys_import_source}, P-14 §3.1).
 *
 * @param columns 비어 있으면 CSV 머리글 전체
 * @param splitColumn 값이 여러 개면 행을 나눌 컬럼. 없으면 null
 */
record ImportFormat(
    Type type,
    String charset,
    char delimiter,
    String rowPath,
    List<Column> columns,
    String splitColumn) {

  static final int MAX_NAME = 80;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  enum Type {
    CSV,
    XML,
    JSON
  }

  /**
   * @param path CSV는 머리글 이름, XML·JSON은 행 안의 경로
   */
  record Column(String name, String path) {}

  /** 저장 검사를 통과한 정의에서 만든다 */
  static ImportFormat of(RecordData source) {
    return new ImportFormat(
        type(source),
        (String) source.get("charset"),
        switch (String.valueOf(source.get("delimiter"))) {
          case "semicolon" -> ';';
          case "tab" -> '\t';
          default -> ',';
        },
        text(source.get("row_path")),
        parseColumns((String) source.get("columns")).orElse(List.of()),
        text(source.get("split_column")));
  }

  static Type type(RecordData source) {
    return switch (String.valueOf(source.get("format"))) {
      case "xml" -> Type.XML;
      case "json" -> Type.JSON;
      default -> Type.CSV;
    };
  }

  /** 앞뒤 공백을 뺀 값. 비었으면 null */
  static String text(Object value) {
    return value instanceof String s && !s.isBlank() ? s.strip() : null;
  }

  /** {@code [{name, path}]}. path를 비우면 name과 같다. 형식이 틀리면 빈 값 */
  static Optional<List<Column>> parseColumns(String json) {
    if (json == null || json.isBlank()) {
      return Optional.of(List.of());
    }
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JacksonException e) {
      return Optional.empty();
    }
    if (root.isNull()) {
      return Optional.of(List.of());
    }
    if (!root.isArray()) {
      return Optional.empty();
    }
    List<Column> columns = new ArrayList<>();
    Set<String> names = new HashSet<>();
    for (JsonNode n : root) {
      JsonNode name = n.get("name");
      JsonNode path = n.get("path");
      if (name == null
          || !name.isString()
          || (path != null && !path.isNull() && !path.isString())) {
        return Optional.empty();
      }
      String key = name.asString().strip();
      if (key.isEmpty() || key.length() > MAX_NAME || !names.add(key)) {
        return Optional.empty();
      }
      String p = path == null || path.isNull() ? "" : path.asString().strip();
      columns.add(new Column(key, p.isEmpty() ? key : p));
    }
    return Optional.of(List.copyOf(columns));
  }
}

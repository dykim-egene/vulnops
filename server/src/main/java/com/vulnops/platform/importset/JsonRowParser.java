package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/** JSON (P-14 §4.3): 최상위나 {@code row_path}가 가리키는 객체 배열. 행을 하나씩 읽고, 배열 뒤도 끝까지 읽어 잘린 파일을 걸러 낸다. */
final class JsonRowParser {

  static final int MAX_DEPTH = 50;

  private static final JsonMapper JSON =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(MAX_DEPTH).build())
                  .build())
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private final List<String> rowPath;
  private final Map<String, List<String>> columns = new LinkedHashMap<>();
  private final RowCollector out;
  private boolean found;

  private JsonRowParser(ImportFormat format, RowCollector out) {
    this.out = out;
    this.rowPath = format.rowPath() == null ? List.of() : segments(format.rowPath());
    format.columns().forEach(c -> columns.put(c.name(), segments(c.path())));
  }

  static void parse(byte[] content, ImportFormat format, RowCollector out) {
    new JsonRowParser(format, out).run(content);
  }

  static boolean validPath(String path) {
    return segments(path).stream().noneMatch(String::isBlank);
  }

  private static List<String> segments(String path) {
    return List.of(path.split("\\.", -1));
  }

  private void run(byte[] content) {
    try (JsonParser p = JSON.createParser(content)) {
      p.nextToken();
      descend(p, 0);
      if (p.nextToken() != null) {
        throw ImportErrors.parse(
            Msg.of("server.import.json", p.currentTokenLocation().getLineNr()));
      }
    } catch (StreamConstraintsException e) {
      throw ImportErrors.limit(Msg.of("server.import.depth", MAX_DEPTH));
    } catch (JacksonException e) {
      // 오류 문구에는 파일 내용이 들어갈 수 있어 줄 번호만 알린다
      int line = e.getLocation() == null ? 1 : Math.max(1, e.getLocation().getLineNr());
      throw ImportErrors.parse(Msg.of("server.import.json", line));
    }
    if (!found) {
      throw notRows();
    }
  }

  private void descend(JsonParser p, int level) {
    if (level == rowPath.size()) {
      if (found || p.currentToken() != JsonToken.START_ARRAY) {
        throw notRows();
      }
      found = true;
      while (p.nextToken() != JsonToken.END_ARRAY) {
        JsonNode row = p.readValueAsTree();
        if (row == null || !row.isObject()) {
          throw notRows();
        }
        add(row);
      }
      return;
    }
    if (p.currentToken() != JsonToken.START_OBJECT) {
      throw notRows();
    }
    while (p.nextToken() != JsonToken.END_OBJECT) {
      boolean next = rowPath.get(level).equals(p.currentName());
      p.nextToken();
      if (next) {
        descend(p, level + 1);
      } else {
        p.skipChildren();
      }
    }
  }

  private void add(JsonNode row) {
    Map<String, String> values = new LinkedHashMap<>();
    columns.forEach((name, path) -> {
      JsonNode n = row;
      for (String s : path) {
        n = n == null ? null : n.get(s);
      }
      values.put(name, text(n));
    });
    out.add(values, null);
  }

  /** 값 목록은 줄바꿈으로 잇는다 (나누기용). 그 밖의 객체·배열은 JSON 그대로 */
  private static String text(JsonNode n) {
    if (n == null || n.isNull()) {
      return "";
    }
    if (n.isArray()) {
      List<String> items = new ArrayList<>();
      for (JsonNode i : n) {
        if (i.isContainer()) {
          return n.toString();
        }
        if (!i.isNull()) {
          items.add(i.asString());
        }
      }
      return String.join("\n", items);
    }
    return n.isObject() ? n.toString() : n.asString();
  }

  private static ApiException notRows() {
    return ImportErrors.parse(Msg.of("server.import.jsonRows"));
  }
}

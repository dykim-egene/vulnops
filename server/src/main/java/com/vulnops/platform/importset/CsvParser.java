package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** CSV (RFC 4180, P-14 §4.1). 첫 줄은 머리글이고 빈 줄은 건너뛴다. */
final class CsvParser {

  private final String text;
  private final char delimiter;
  private final int maxColumns;
  private final RowCollector out;
  private int pos;
  private int line = 1;

  private CsvParser(String text, char delimiter, int maxColumns, RowCollector out) {
    this.text = text;
    this.delimiter = delimiter;
    this.maxColumns = maxColumns;
    this.out = out;
  }

  static void parse(String text, ImportFormat format, int maxColumns, RowCollector out) {
    new CsvParser(text, format.delimiter(), maxColumns, out).run(format);
  }

  private void run(ImportFormat format) {
    List<String> header = record();
    if (header == null) {
      throw ImportErrors.parse(Msg.of("server.import.empty"));
    }
    if (header.size() > maxColumns) {
      throw tooManyColumns();
    }
    Map<String, Integer> index = new HashMap<>();
    for (int i = 0; i < header.size(); i++) {
      String name = header.get(i).strip();
      if (name.isEmpty()) {
        throw ImportErrors.parse(Msg.of("server.import.header", i + 1));
      }
      if (index.put(name, i) != null) {
        throw ImportErrors.parse(Msg.of("server.import.headerDuplicate", name));
      }
    }
    Map<String, Integer> columns = new LinkedHashMap<>();
    if (format.columns().isEmpty()) {
      header.forEach(h -> columns.put(h.strip(), index.get(h.strip())));
    } else {
      for (ImportFormat.Column c : format.columns()) {
        columns.put(c.name(), required(index, c.path()));
      }
    }
    if (format.splitColumn() != null) {
      required(columns, format.splitColumn());
    }
    for (List<String> r = record(); r != null; r = record()) {
      Map<String, String> values = new LinkedHashMap<>();
      for (Map.Entry<String, Integer> c : columns.entrySet()) {
        values.put(c.getKey(), c.getValue() < r.size() ? r.get(c.getValue()) : "");
      }
      out.add(
          values,
          r.size() == header.size()
              ? null
              : Msg.of("server.import.columnCount", r.size(), header.size()));
    }
  }

  private static int required(Map<String, Integer> index, String name) {
    Integer i = index.get(name);
    if (i == null) {
      throw ImportErrors.parse(Msg.of("server.import.headerMissing", name));
    }
    return i;
  }

  private ApiException tooManyColumns() {
    return ImportErrors.limit(Msg.of("server.import.columnsTooMany", maxColumns));
  }

  /** 다음 레코드. 파일이 끝났으면 null */
  private List<String> record() {
    while (pos < text.length()) {
      List<String> fields = new ArrayList<>();
      boolean quoted = false;
      while (true) {
        quoted |= pos < text.length() && text.charAt(pos) == '"';
        fields.add(field());
        // 머리글보다 훨씬 긴 행이 메모리를 채우지 못하게 한다. 컬럼 수가 다른 행의 오류는 부른 쪽이 남긴다
        if (fields.size() > maxColumns + 1) {
          throw tooManyColumns();
        }
        if (pos < text.length() && text.charAt(pos) == delimiter) {
          pos++;
          continue;
        }
        break;
      }
      newline();
      if (fields.size() > 1 || quoted || !fields.getFirst().isBlank()) {
        return fields;
      }
    }
    return null;
  }

  private String field() {
    if (pos >= text.length() || text.charAt(pos) != '"') {
      int start = pos;
      while (pos < text.length()) {
        char c = text.charAt(pos);
        if (c == delimiter || c == '\n' || c == '\r') {
          break;
        }
        pos++;
      }
      return text.substring(start, pos);
    }
    int opened = line;
    StringBuilder sb = new StringBuilder();
    pos++;
    while (pos < text.length()) {
      char c = text.charAt(pos++);
      if (c == '"') {
        if (pos < text.length() && text.charAt(pos) == '"') {
          sb.append('"');
          pos++;
          continue;
        }
        if (pos < text.length()) {
          char next = text.charAt(pos);
          if (next != delimiter && next != '\n' && next != '\r') {
            throw ImportErrors.parse(Msg.of("server.import.quote", line));
          }
        }
        return sb.toString();
      }
      if (c == '\n' || (c == '\r' && !(pos < text.length() && text.charAt(pos) == '\n'))) {
        line++;
      }
      sb.append(c);
    }
    throw ImportErrors.parse(Msg.of("server.import.quote", opened));
  }

  private void newline() {
    if (pos < text.length()) {
      if (text.charAt(pos) == '\r') {
        pos++;
        if (pos < text.length() && text.charAt(pos) == '\n') {
          pos++;
        }
      } else {
        pos++;
      }
      line++;
    }
  }
}

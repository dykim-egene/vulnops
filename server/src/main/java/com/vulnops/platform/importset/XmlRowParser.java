package com.vulnops.platform.importset;

import com.vulnops.common.Msg;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * XML (P-14 §4.2). 앞에서부터 한 번만 읽으므로 {@code ../} 값은 행보다 앞에 나온 것만 쓸 수 있다. DTD와 외부 엔티티는 끄고, DOCTYPE이
 * 있으면 거부한다.
 */
final class XmlRowParser {

  static final int MAX_DEPTH = 50;

  private static final XMLInputFactory FACTORY = factory();

  /** 읽는 중인 요소 */
  private record Open(String name, Map<String, String> attributes) {
    boolean matches(RowPath.Step s) {
      return name.equals(s.name())
          && (s.attribute() == null || s.value().equals(attributes.get(s.attribute())));
    }
  }

  /** 컬럼 하나의 값을 모으는 곳. 기준 요소({@code ../}만큼 올라간 조상)가 새로 시작되면 비운다 */
  private final class Capture {
    final String name;
    final RowPath path;

    /** 기준 요소의 깊이 */
    final int base;

    /** 값이 있는 요소의 깊이 */
    final int target;

    final List<String> values = new ArrayList<>();
    long length;

    /** 텍스트를 모으는 중이면 null이 아니다 */
    StringBuilder text;

    Capture(String name, RowPath path) {
      this.name = name;
      this.path = path;
      this.base = row.size() - path.ups();
      this.target = base + path.steps().size();
    }

    void start(int depth) {
      if (depth == base && matched >= base) {
        values.clear();
        length = 0;
      }
      if (depth != target || matched < base || !onPath()) {
        return;
      }
      if (path.attribute() == null) {
        text = new StringBuilder();
      } else if (stack.get(depth - 1).attributes().get(path.attribute()) instanceof String v) {
        keep(v);
      }
    }

    void end(int depth) {
      if (text != null && depth == target) {
        keep(text.toString());
        text = null;
      }
    }

    void characters(String s) {
      if (text != null) {
        text.append(s);
        out.checkLength(text.length());
      }
    }

    private boolean onPath() {
      for (int i = 0; i < path.steps().size(); i++) {
        if (!stack.get(base + i).matches(path.steps().get(i))) {
          return false;
        }
      }
      return true;
    }

    private void keep(String value) {
      String v = value.strip();
      if (!v.isEmpty()) {
        values.add(v);
        length += v.length() + 1L;
        out.checkLength(length - 1);
      }
    }
  }

  private final List<RowPath.Step> row;
  private final List<Capture> captures = new ArrayList<>();
  private final RowCollector out;
  private final List<Open> stack = new ArrayList<>();

  /** 스택의 앞에서부터 행 경로와 일치하는 요소 수 */
  private int matched;

  private XmlRowParser(ImportFormat format, RowCollector out) {
    this.out = out;
    this.row = RowPath.parseRow(format.rowPath()).orElseThrow();
    for (ImportFormat.Column c : format.columns()) {
      captures.add(new Capture(c.name(), RowPath.parse(c.path()).orElseThrow()));
    }
  }

  static void parse(byte[] content, ImportFormat format, RowCollector out) {
    new XmlRowParser(format, out).run(content);
  }

  private static XMLInputFactory factory() {
    XMLInputFactory f = XMLInputFactory.newDefaultFactory();
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    f.setXMLResolver((publicId, systemId, baseUri, namespace) -> {
      throw new XMLStreamException("External entities are not allowed");
    });
    return f;
  }

  private void run(byte[] content) {
    XMLStreamReader reader = null;
    try {
      reader = FACTORY.createXMLStreamReader(new ByteArrayInputStream(content));
      while (reader.hasNext()) {
        switch (reader.next()) {
          case XMLStreamConstants.START_ELEMENT -> start(reader);
          case XMLStreamConstants.END_ELEMENT -> end();
          case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
            String s = null;
            for (Capture c : captures) {
              if (c.text != null) {
                s = s == null ? reader.getText() : s;
                c.characters(s);
              }
            }
          }
          case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
              throw ImportErrors.parse(Msg.of("server.import.doctype"));
          default -> {}
        }
      }
    } catch (XMLStreamException e) {
      // 오류 문구에는 파일 내용이 들어갈 수 있어 줄 번호만 알린다
      int line = e.getLocation() == null ? 1 : Math.max(1, e.getLocation().getLineNumber());
      throw ImportErrors.parse(Msg.of("server.import.xml", line));
    } finally {
      close(reader);
    }
  }

  private void start(XMLStreamReader reader) {
    Map<String, String> attributes = new LinkedHashMap<>();
    for (int i = 0; i < reader.getAttributeCount(); i++) {
      attributes.put(reader.getAttributeLocalName(i), reader.getAttributeValue(i));
    }
    stack.add(new Open(reader.getLocalName(), attributes));
    int depth = stack.size();
    if (depth > MAX_DEPTH) {
      throw ImportErrors.limit(Msg.of("server.import.depth", MAX_DEPTH));
    }
    if (matched == depth - 1
        && depth <= row.size()
        && stack.getLast().matches(row.get(depth - 1))) {
      matched = depth;
    }
    captures.forEach(c -> c.start(depth));
  }

  private void end() {
    int depth = stack.size();
    captures.forEach(c -> c.end(depth));
    if (depth == row.size() && matched == depth) {
      Map<String, String> values = new LinkedHashMap<>();
      captures.forEach(c -> values.put(c.name, String.join("\n", c.values)));
      out.add(values, null);
    }
    stack.removeLast();
    matched = Math.min(matched, stack.size());
  }

  private static void close(XMLStreamReader reader) {
    if (reader != null) {
      try {
        reader.close();
      } catch (XMLStreamException e) {
        // 메모리에서 읽으므로 닫지 못해도 남는 자원이 없다
      }
    }
  }
}

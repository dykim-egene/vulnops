package com.vulnops.platform.importset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import com.vulnops.platform.importset.ImportFormat.Column;
import com.vulnops.platform.importset.ImportFormat.Type;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** P-14 §4: 파일 해석과 상한 */
class ImportParserTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String NESSUS_ROW = "/NessusClientData_v2/Report/ReportHost/ReportItem";
  private static final List<Column> NESSUS_COLUMNS =
      List.of(
          new Column("host", "../@name"),
          new Column("host_ip", "../HostProperties/tag[@name=host-ip]"),
          new Column("plugin_id", "@pluginID"),
          new Column("risk", "risk_factor"),
          new Column("cve", "cve"));

  private final ImportParser parser = parser(50_000, 200, 64, 100);

  // ---------------------------------------------------------------- CSV

  @Test
  void csvKeepsQuotedSeparatorsAndLineBreaks() {
    List<Map<String, String>> rows =
        csv("host,note\r\nweb-1,\"a, b\r\nc \"\"d\"\"\"\r\n\r\n web-2 ,\nweb-3,\"\"");
    assertThat(rows)
        .containsExactly(
            Map.of("host", "web-1", "note", "a, b\r\nc \"d\""),
            Map.of("host", "web-2", "note", ""),
            Map.of("host", "web-3", "note", ""));
  }

  @Test
  void csvReadsBomAndMs949() {
    byte[] bom = "﻿이름,값\n서버,1".getBytes(StandardCharsets.UTF_8);
    assertThat(values(parser.parse(bom, csvFormat("utf-8", ',', List.of(), null))))
        .containsExactly(Map.of("이름", "서버", "값", "1"));
    byte[] ms949 = "이름;값\n똠방각하;뷁".getBytes(Charset.forName("MS949"));
    assertThat(values(parser.parse(ms949, csvFormat("ms949", ';', List.of(), null))))
        .containsExactly(Map.of("이름", "똠방각하", "값", "뷁"));
    // 문자 집합이 틀리면 깨진 글자로 저장하지 않고 줄 번호를 알린다
    rejected(
        () -> parser.parse(ms949, csvFormat("utf-8", ';', List.of(), null)),
        "IMPORT_PARSE_ERROR",
        "Line 1");
  }

  @Test
  void csvSelectsColumnsByHeader() {
    ImportFormat f = csvFormat("utf-8", ',', List.of(new Column("host", "Host Name")), null);
    assertThat(values(parser.parse(utf8("Risk,Host Name\nHigh,web-1"), f)))
        .containsExactly(Map.of("host", "web-1"));
    rejected(() -> parser.parse(utf8("Risk\nHigh"), f), "IMPORT_PARSE_ERROR", "Host Name");
  }

  @Test
  void csvRowWithOtherColumnCountFailsAlone() {
    List<ParsedRow> rows =
        parser.parse(utf8("a,b\n1,2\n3\n4,5,6\n7,8"), csvFormat("utf-8", ',', List.of(), null));
    assertThat(rows).extracting(r -> r.error() != null).containsExactly(false, true, true, false);
    assertThat(rows).extracting(ParsedRow::number).containsExactly(1, 2, 3, 4);
  }

  @Test
  void csvHeaderAndQuoteProblemsRejectTheFile() {
    rejected(() -> csv("a,,c\n1,2,3"), "IMPORT_PARSE_ERROR", "Column 2");
    rejected(() -> csv("a,b, a\n1,2,3"), "IMPORT_PARSE_ERROR", "more than once");
    rejected(() -> csv("a\n1\n\"open\n2"), "IMPORT_PARSE_ERROR", "line 3");
    rejected(() -> csv("a\n\"x\"y"), "IMPORT_PARSE_ERROR", "line 2");
    rejected(() -> csv("\n\n"), "IMPORT_PARSE_ERROR", "empty");
  }

  @Test
  void splitColumnMakesOneRowPerValue() {
    ImportFormat f = csvFormat("utf-8", ',', List.of(), "cve");
    List<ParsedRow> rows =
        parser.parse(utf8("host,cve\na,\"CVE-1, CVE-2\nCVE-1\"\nb,\nc,CVE-3;"), f);
    assertThat(values(rows))
        .extracting(v -> v.get("host") + ":" + v.get("cve"))
        .containsExactly("a:CVE-1", "a:CVE-2", "b:", "c:CVE-3");
    assertThat(rows).extracting(ParsedRow::number).containsExactly(1, 1, 2, 3);
  }

  // ---------------------------------------------------------------- XML

  @Test
  void nessusItemsGetHostValuesAndOneRowPerCve() {
    String xml =
        """
        <?xml version="1.0" ?>
        <NessusClientData_v2><Policy><ReportItem pluginID="0"/></Policy><Report name="r">
        <ReportHost name="web-1"><HostProperties>
          <tag name="os">linux</tag><tag name="host-ip">10.0.0.1</tag></HostProperties>
          <ReportItem port="443" pluginID="100"><risk_factor>High</risk_factor>
            <cve>CVE-2026-1</cve><cve>CVE-2026-2</cve><cve>CVE-2026-3</cve></ReportItem>
          <ReportItem port="0" pluginID="200"><risk_factor><![CDATA[a < b]]> &amp; c</risk_factor></ReportItem>
        </ReportHost>
        <ReportHost name="db-1"><HostProperties/>
          <ReportItem pluginID="300"/></ReportHost>
        </Report></NessusClientData_v2>
        """;
    List<Map<String, String>> rows = values(parser.parse(utf8(xml), nessus("cve")));
    assertThat(rows)
        .extracting(r -> String.join("|", r.values()))
        .containsExactly(
            "web-1|10.0.0.1|100|High|CVE-2026-1",
            "web-1|10.0.0.1|100|High|CVE-2026-2",
            "web-1|10.0.0.1|100|High|CVE-2026-3",
            "web-1|10.0.0.1|200|a < b & c|",
            // 앞 호스트의 IP가 남지 않는다
            "db-1||300||");
  }

  @Test
  void xmlWithDoctypeOrEntitiesIsRejected() {
    for (String doctype :
        List.of(
            "<!DOCTYPE a>",
            "<!DOCTYPE a SYSTEM \"http://127.0.0.1:1/x.dtd\">",
            "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>",
            "<!DOCTYPE a [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;&a;\">]>")) {
      ImportFormat f = xml("/a/b", new Column("v", "c"));
      rejected(
          () -> parser.parse(utf8(doctype + "<a><b><c>&x;&b;</c></b></a>"), f),
          "IMPORT_PARSE_ERROR",
          "DOCTYPE");
    }
    // 선언하지 않은 엔티티
    rejected(
        () -> parser.parse(utf8("<a><b><c>&x;</c></b></a>"), xml("/a/b", new Column("v", "c"))),
        "IMPORT_PARSE_ERROR",
        "");
  }

  @Test
  void brokenOrTooDeepXmlIsRejectedWithoutItsContent() {
    ImportFormat f = xml("/a/b", new Column("v", "c"));
    assertThatThrownBy(() -> parser.parse(utf8("<a>\n<b><secret></b></a>"), f))
        .hasMessageContaining("line 2")
        .hasMessageNotContaining("secret");
    rejected(
        () -> parser.parse(utf8("<a>" + "<n>".repeat(50) + "</n>".repeat(50) + "</a>"), f),
        "IMPORT_LIMIT_EXCEEDED",
        "50");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "/",
        "//a",
        "a//b",
        "a/",
        "../",
        "@a/b",
        "a[b=c]",
        "a[@b]",
        "a[@b='c']",
        "a[1]",
        "*",
        "a/../b",
        "ns:a",
        "text()"
      })
  void otherXpathIsNotAccepted(String path) {
    assertThat(RowPath.parse(path)).isEmpty();
  }

  @Test
  void rowPathIsAPathOfElements() {
    assertThat(RowPath.parseRow(NESSUS_ROW)).hasValueSatisfying(s -> assertThat(s).hasSize(4));
    for (String bad : List.of("../a", "a/@b", "//a")) {
      assertThat(RowPath.parseRow(bad)).isEmpty();
    }
    assertThat(RowPath.parse("../../p/tag[@name=a/b c]/@x"))
        .hasValue(
            new RowPath(
                2,
                List.of(
                    new RowPath.Step("p", null, null), new RowPath.Step("tag", "name", "a/b c")),
                "x"));
  }

  // ---------------------------------------------------------------- JSON

  @Test
  void jsonRowsAreReadFromThePath() {
    String json =
        """
        {"meta": {"items": 1}, "data": {"items": [
          {"asset": {"hostname": "web-1"}, "score": 7.50, "on": true, "cves": ["CVE-1", "CVE-2"]},
          {"asset": null, "score": null, "tags": {"a": 1}}]}, "end": 1}
        """;
    ImportFormat f =
        json(
            "data.items",
            new Column("host", "asset.hostname"),
            new Column("score", "score"),
            new Column("on", "on"),
            new Column("cves", "cves"),
            new Column("tags", "tags"));
    assertThat(values(parser.parse(utf8(json), f)))
        .extracting(r -> String.join("|", r.values()))
        .containsExactly("web-1|7.50|true|CVE-1\nCVE-2|", "||||{\"a\":1}");
    assertThat(values(parser.parse(utf8("﻿[{\"a\":\"1\"}]"), json(null, new Column("a", "a")))))
        .containsExactly(Map.of("a", "1"));
    assertThat(parser.parse(utf8("[]"), json(null, new Column("a", "a")))).isEmpty();
  }

  @Test
  void jsonProblemsRejectTheFile() {
    ImportFormat top = json(null, new Column("a", "a"));
    for (String notRows : List.of("{\"a\":1}", "[1]", "3")) {
      rejected(() -> parser.parse(utf8(notRows), top), "IMPORT_PARSE_ERROR", "no list");
    }
    rejected(
        () -> parser.parse(utf8("{\"b\":[]}"), json("a", new Column("a", "a"))),
        "IMPORT_PARSE_ERROR",
        "no list");
    // 배열을 다 읽은 뒤의 오류와 잘린 파일
    for (String broken : List.of("[{\"a\":1}", "[{\"a\":1}] x", "[{\"a\":1}] []", "[{\"a\":\n}]")) {
      rejected(() -> parser.parse(utf8(broken), top), "IMPORT_PARSE_ERROR", "JSON");
    }
    rejected(
        () -> parser.parse(utf8("[{\"a\":" + "[".repeat(60) + "]".repeat(60) + "}]"), top),
        "IMPORT_LIMIT_EXCEEDED",
        "50");
    // jsonb에 넣을 수 없는 문자
    for (String bad : List.of("\\u0000", "\\ud800")) {
      rejected(
          () -> parser.parse(utf8("[{\"a\":\"" + bad + "\"}]"), top),
          "IMPORT_PARSE_ERROR",
          "Row 1");
    }
  }

  // ---------------------------------------------------------------- 상한

  @Test
  void limitsRejectTheWholeFile() {
    ImportParser small = parser(2, 2, 1, 1);
    ImportFormat f = csvFormat("utf-8", ',', List.of(), null);
    assertThat(small.parse(utf8("a,b\n1,2\n3,4"), f)).hasSize(2);
    rejected(() -> small.parse(utf8("a\n1\n2\n3"), f), "IMPORT_LIMIT_EXCEEDED", "2 rows");
    rejected(() -> small.parse(utf8("a,b,c\n1,2,3"), f), "IMPORT_LIMIT_EXCEEDED", "2 columns");
    assertThat(small.parse(utf8("a\n" + "x".repeat(1024)), f)).hasSize(1);
    // 글자 수가 아니라 바이트로 잰다
    rejected(() -> small.parse(utf8("a\n" + "가".repeat(342)), f), "IMPORT_LIMIT_EXCEEDED", "1 KB");
    // 나눈 뒤의 행 수
    rejected(
        () -> small.parse(utf8("a\nx;y;z"), csvFormat("utf-8", ',', List.of(), "a")),
        "IMPORT_LIMIT_EXCEEDED",
        "2 rows");
    rejected(
        () ->
            small.parse(
                utf8("<a><b><c>" + "x".repeat(2000) + "</c></b></a>"),
                xml("/a/b", new Column("v", "c"))),
        "IMPORT_LIMIT_EXCEEDED",
        "1 KB");
  }

  @Test
  void copiedParentValuesCountTowardTheTotal() {
    // 60KB 값 하나가 행마다 복사된다: 파일은 70KB지만 행을 더하면 60MB
    String xml = "<a n=\"" + "x".repeat(60_000) + "\">" + "<b/>".repeat(1000) + "</a>";
    ImportFormat f = xml("/a/b", new Column("n", "../@n"));
    assertThat(parser.parse(utf8(xml), f)).hasSize(1000);
    rejected(
        () -> parser(50_000, 200, 64, 10).parse(utf8(xml), f), "IMPORT_LIMIT_EXCEEDED", "10 MB");
  }

  @Test
  void binaryFilesAreRejected() {
    ImportFormat f = csvFormat("utf-8", ',', List.of(), null);
    for (byte[] b :
        List.of(
            new byte[] {'P', 'K', 3, 4, 'a'},
            new byte[] {0x1f, (byte) 0x8b, 8},
            "a,b".getBytes(StandardCharsets.UTF_16LE))) {
      rejected(() -> parser.parse(b, f), "IMPORT_PARSE_ERROR", "not a text file");
    }
    rejected(() -> parser.parse(new byte[0], f), "IMPORT_PARSE_ERROR", "empty");
  }

  // ---------------------------------------------------------------- 도우미

  private static ImportParser parser(int rows, int columns, int valueKb, int totalMb) {
    return new ImportParser(
        new ImportProperties(25, rows, columns, valueKb, totalMb, 2, Duration.ofMinutes(2)));
  }

  private List<Map<String, String>> csv(String text) {
    return values(parser.parse(utf8(text), csvFormat("utf-8", ',', List.of(), null)));
  }

  private static ImportFormat csvFormat(
      String charset, char delimiter, List<Column> columns, String split) {
    return new ImportFormat(Type.CSV, charset, delimiter, null, columns, split);
  }

  private static ImportFormat nessus(String split) {
    return new ImportFormat(Type.XML, "utf-8", ',', NESSUS_ROW, NESSUS_COLUMNS, split);
  }

  private static ImportFormat xml(String rowPath, Column... columns) {
    return new ImportFormat(Type.XML, "utf-8", ',', rowPath, List.of(columns), null);
  }

  private static ImportFormat json(String rowPath, Column... columns) {
    return new ImportFormat(Type.JSON, "utf-8", ',', rowPath, List.of(columns), null);
  }

  private static List<Map<String, String>> values(List<ParsedRow> rows) {
    List<Map<String, String>> out = new ArrayList<>();
    for (ParsedRow r : rows) {
      out.add(
          JSON.readValue(
              r.json(), new TypeReference<java.util.LinkedHashMap<String, String>>() {}));
    }
    return out;
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static void rejected(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code, String message) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> {
              assertThat(e.code()).isEqualTo(code);
              assertThat(e.getMessage()).contains(message);
            });
  }
}

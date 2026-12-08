package com.vulnops.platform.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 패키지 원문은 영어이고 화면에 나오는 이름은 모두 한국어 번역이 있다 (P-19 §6). */
class PackageTranslationsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern HANGUL = Pattern.compile("[가-힣]");
  private static final Pattern MESSAGE_CALL = Pattern.compile("gs\\.getMessage\\('([^']+)'");
  private static final Path PLATFORM = Path.of("src/main/resources/packages");
  private static final Path APPS = Path.of("../apps");

  private record Entry(String file, String table, JsonNode payload) {
    String text(String field) {
      return payload.path(field).asString("");
    }

    boolean korean() {
      return "ko".equals(text("language"));
    }
  }

  @Test
  void packageSourcesAreEnglish() throws IOException {
    List<Entry> all = new ArrayList<>(entries(PLATFORM));
    all.addAll(entries(APPS));
    assertThat(all)
        .filteredOn(e -> !e.korean() && !e.table().equals("sys_language"))
        .filteredOn(e -> HANGUL.matcher(e.payload().toString()).find())
        .isEmpty();
  }

  @Test
  void languagePackCoversBaseline() throws IOException {
    List<Entry> platform = entries(PLATFORM);
    assertThat(missing(platform, platform)).isEmpty();
  }

  @Test
  void appsCarryTheirOwnTranslations() throws IOException {
    List<Entry> apps = entries(APPS);
    assertThat(apps).isNotEmpty();
    assertThat(missing(apps, apps)).isEmpty();
  }

  /** 번역해야 하는 이름 중 {@code translations}에 없는 것 */
  private static List<String> missing(List<Entry> sources, List<Entry> translations) {
    Set<String> have = new HashSet<>();
    Map<String, String> duplicates = new HashMap<>();
    for (Entry e : translations) {
      if (e.korean()) {
        String key = key(e);
        assertThat(duplicates.put(key, e.file())).as("duplicate " + key).isNull();
        have.add(key);
      }
    }
    Set<String> need = new HashSet<>();
    for (Entry e : sources) {
      if (e.korean()) {
        continue;
      }
      switch (e.table()) {
        case "sys_db_object" -> need.add("label|" + e.text("name") + "|");
        case "sys_dictionary" -> {
          String element = e.text("element");
          if (!element.isEmpty() && !element.startsWith("sys_")) {
            need.add("label|" + e.text("name") + "|" + element);
          } else if (!element.isEmpty()) {
            need.add("label|*|" + element);
          }
        }
        case "sys_choice" -> {
          // 빈 값 항목(보호 정책의 None)은 레코드 엔진이 저장할 수 없어 번역하지 않는다 (P-19 결정 로그)
          if (!e.text("value").isEmpty()) {
            need.add("choice|" + e.text("name") + "|" + e.text("element") + "|" + e.text("value"));
          }
        }
        case "sys_app_application", "sys_app_module" ->
            need.add("value|" + e.table() + "|title|" + e.text("title"));
        case "sys_ui_form" -> layoutTexts(e.payload().path("layout"), need);
        default -> {}
      }
      MESSAGE_CALL
          .matcher(e.text("script"))
          .results()
          .forEach(m -> need.add("message|" + m.group(1)));
    }
    need.removeAll(have);
    return need.stream().sorted().toList();
  }

  private static String key(Entry e) {
    return switch (e.table()) {
      case "sys_documentation" -> "label|" + e.text("name") + "|" + e.text("element");
      case "sys_choice" ->
          "choice|" + e.text("name") + "|" + e.text("element") + "|" + e.text("value");
      case "sys_translated" ->
          "value|" + e.text("name") + "|" + e.text("element") + "|" + e.text("value");
      case "sys_ui_message" -> "message|" + e.text("key");
      default -> throw new IllegalStateException("unexpected translation table " + e.table());
    };
  }

  private static void layoutTexts(JsonNode layout, Set<String> need) {
    for (JsonNode s : layout.path("sections")) {
      message(s.path("title"), need);
      s.path("elements").forEach(el -> message(el.path("text"), need));
    }
    layout.path("related_lists").forEach(r -> message(r.path("label"), need));
  }

  private static void message(JsonNode text, Set<String> need) {
    if (text.isString() && !text.asString().isEmpty()) {
      need.add("message|" + text.asString());
    }
  }

  private static List<Entry> entries(Path root) throws IOException {
    List<Entry> out = new ArrayList<>();
    try (Stream<Path> files = Files.walk(root)) {
      for (Path f : files.filter(p -> p.toString().endsWith(".json")).toList()) {
        for (JsonNode e : JSON.readTree(f.toFile()).path("entries")) {
          out.add(
              new Entry(f.getFileName().toString(), e.path("table").asString(), e.path("payload")));
        }
      }
    }
    return out;
  }
}

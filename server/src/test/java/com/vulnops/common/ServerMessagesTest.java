package com.vulnops.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 서버 문구의 누락 검사 (P-19): 코드의 키 = 영어 원문 = 한국어 번역, 코드에 한국어 문구가 없다. */
class ServerMessagesTest {

  private static final Path SOURCES = Path.of("src/main/java");
  private static final Path SCRIPTS = Path.of("src/main/resources/script");
  private static final Pattern KEY = Pattern.compile("\"(server\\.[A-Za-z0-9.]+)\"");
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d{1,2}}");
  private static final Pattern HANGUL = Pattern.compile("[가-힣]");

  /** 주석 또는 문자열 (주석 안의 따옴표와 문자열 안의 {@code //}를 구분한다) */
  private static final Pattern TOKEN =
      Pattern.compile(
          "//[^\\n]*|/\\*[\\s\\S]*?\\*/|\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\""
              + "|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`");

  @Test
  void everyKeyInCodeHasAnEnglishSourceAndNoneIsUnused() throws IOException {
    Set<String> used = new TreeSet<>();
    for (Path file : files(SOURCES, ".java")) {
      KEY.matcher(Files.readString(file)).results().forEach(m -> used.add(m.group(1)));
    }
    assertThat(used).isNotEmpty();
    assertThat(MessageCatalog.keys()).containsExactlyInAnyOrderElementsOf(used);
  }

  @Test
  void koreanPackTranslatesEveryServerMessageWithTheSamePlaceholders() throws IOException {
    Map<String, String> korean = koreanServerMessages();
    assertThat(korean.keySet()).containsExactlyInAnyOrderElementsOf(MessageCatalog.keys());
    assertThat(korean)
        .allSatisfy((key, text) ->
            assertThat(placeholders(text))
                .as(key)
                .isEqualTo(placeholders(MessageCatalog.english(key).orElseThrow())));
  }

  @Test
  void serverCodeHasNoKoreanText() throws IOException {
    List<String> found = new ArrayList<>();
    List<Path> all = new ArrayList<>(files(SOURCES, ".java"));
    all.addAll(files(SCRIPTS, ".js"));
    for (Path file : all) {
      TOKEN
          .matcher(Files.readString(file))
          .results()
          .map(m -> m.group())
          .filter(t -> !t.startsWith("//") && !t.startsWith("/*") && HANGUL.matcher(t).find())
          .forEach(t -> found.add(file + ": " + t));
    }
    assertThat(found).isEmpty();
  }

  private static List<String> placeholders(String text) {
    return PLACEHOLDER.matcher(text).results().map(m -> m.group()).sorted().toList();
  }

  private static List<Path> files(Path root, String suffix) throws IOException {
    try (Stream<Path> s = Files.walk(root)) {
      List<Path> out = s.filter(p -> p.toString().endsWith(suffix)).toList();
      assertThat(out).isNotEmpty();
      return out;
    }
  }

  private static Map<String, String> koreanServerMessages() throws IOException {
    Resource[] packs =
        new PathMatchingResourcePatternResolver().getResources("classpath:packages/lang-ko-*.json");
    assertThat(packs).hasSize(1);
    JsonNode doc = JsonMapper.builder().build().readTree(packs[0].getInputStream());
    Map<String, String> out = new TreeMap<>();
    for (JsonNode e : doc.path("entries")) {
      String key = e.path("payload").path("key").asString("");
      if (key.startsWith(MessageCatalog.PREFIX)) {
        out.put(key, e.path("payload").path("message").asString());
      }
    }
    return out;
  }
}

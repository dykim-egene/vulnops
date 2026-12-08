package com.vulnops.common;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;

/** 서버 문구의 영어 원문 ({@code messages/en.properties}, P-19 §12.2). 번역은 {@code sys_ui_message} 레코드다. */
public final class MessageCatalog {

  /** 서버 문구 키의 접두어. 화면 문구와 같은 테이블을 쓰므로 이것으로 구분한다 */
  public static final String PREFIX = "server.";

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d{1,2})}");

  private static final Properties ENGLISH = load();

  private MessageCatalog() {}

  private static Properties load() {
    Properties p = new Properties();
    try (Reader in =
        new InputStreamReader(
            new ClassPathResource("messages/en.properties").getInputStream(),
            StandardCharsets.UTF_8)) {
      p.load(in);
      return p;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static Optional<String> english(String key) {
    return Optional.ofNullable(ENGLISH.getProperty(key));
  }

  public static Set<String> keys() {
    return ENGLISH.stringPropertyNames();
  }

  /** {@code {0}}, {@code {1}} 치환. 인자 안의 자리표시자는 다시 해석하지 않으며, 인자가 없는 자리는 그대로 둔다 */
  public static String format(String message, List<String> args) {
    if (args.isEmpty()) {
      return message;
    }
    Matcher m = PLACEHOLDER.matcher(message);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      int i = Integer.parseInt(m.group(1));
      m.appendReplacement(out, Matcher.quoteReplacement(i < args.size() ? args.get(i) : m.group()));
    }
    return m.appendTail(out).toString();
  }
}

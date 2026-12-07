package com.vulnops.platform.i18n;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 서버 메시지의 영어 원문 ({@code messages/en.properties}, P-19 §12.2). 번역은 {@code sys_ui_message} 레코드다. */
@Component
public class MessageCatalog {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d{1,2})}");

  private final Properties english = new Properties();

  public MessageCatalog() {
    try (Reader in =
        new InputStreamReader(
            new ClassPathResource("messages/en.properties").getInputStream(),
            StandardCharsets.UTF_8)) {
      english.load(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Optional<String> english(String key) {
    return Optional.ofNullable(english.getProperty(key));
  }

  /** {@code {0}}, {@code {1}} 치환. 인자 안의 자리표시자는 다시 해석하지 않으며, 인자가 없는 자리는 그대로 둔다 */
  static String format(String message, List<String> args) {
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

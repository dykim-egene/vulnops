package com.vulnops.common;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * 사용자에게 보여 줄 문구: 언어를 모르는 코드(파서·검증기)가 키와 인자만 만들고, 응답을 만들 때 {@link MessageResolver}가 사용자 언어로 바꾼다
 * (P-19 §4). 영어 원문은 {@link MessageCatalog}에 있다.
 *
 * @param key null이면 번역하지 않는 문구 ({@link #text})
 * @param args {@code {0}}, {@code {1}} 자리의 값. {@link Msg}를 넣으면 같은 언어로 바꾼다
 */
public record Msg(String key, List<Object> args) {

  public static Msg of(String key, Object... args) {
    return new Msg(key, Collections.unmodifiableList(Arrays.asList(args.clone())));
  }

  /** 스크립트가 만든 문구처럼 이미 완성된 문장 */
  public static Msg text(String text) {
    return new Msg(null, List.of(text == null ? "" : text));
  }

  /** 로그·예외 메시지용 영어 문구 */
  public String english() {
    return render(k -> MessageCatalog.english(k).orElse(k));
  }

  /**
   * @param lookup 키 → 치환 전 문구
   */
  public String render(UnaryOperator<String> lookup) {
    if (key == null) {
      return args.getFirst().toString();
    }
    return MessageCatalog.format(
        lookup.apply(key),
        args.stream().map(a -> a instanceof Msg m ? m.render(lookup) : String.valueOf(a)).toList());
  }

  @Override
  public String toString() {
    return english();
  }
}

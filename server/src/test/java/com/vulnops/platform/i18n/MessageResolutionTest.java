package com.vulnops.platform.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.common.MessageCatalog;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MessageResolutionTest {

  @Test
  void formatReplacesPlaceholdersOnce() {
    assertThat(MessageCatalog.format("{1} of {0}", List.of("10", "3"))).isEqualTo("3 of 10");
    // 인자에 든 자리표시자·정규식 문자는 해석하지 않고, 인자가 없는 자리는 그대로 둔다
    assertThat(MessageCatalog.format("{0} {1} {2}", List.of("{1}", "$1\\")))
        .isEqualTo("{1} $1\\ {2}");
    assertThat(MessageCatalog.format("{0}", List.of())).isEqualTo("{0}");
  }

  @Test
  void resolveStopsAtEnglishOriginal() {
    Map<String, String> ko = Map.of("ko", "한국어");
    assertThat(TranslationService.resolve(List.of("ko", "en"), ko::get, "Korean")).isEqualTo("한국어");
    // 영어 사용자는 테넌트 기본 언어(ko) 번역이 아니라 영어 원문을 본다
    assertThat(TranslationService.resolve(List.of("en", "ko"), ko::get, "Korean"))
        .isEqualTo("Korean");
    assertThat(TranslationService.resolve(List.of("fr", "ko", "en"), ko::get, "Korean"))
        .isEqualTo("한국어");
  }
}

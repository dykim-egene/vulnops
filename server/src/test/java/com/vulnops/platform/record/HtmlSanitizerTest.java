package com.vulnops.platform.record;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** P-08 §6.6 html 허용 목록 */
class HtmlSanitizerTest {

  @Test
  void keepsAllowedFormatting() {
    String html =
        "<h3>조치 방법</h3><p>OpenSSL을 <strong>3.0.15</strong> 이상으로 <em>업그레이드</em>합니다.</p>"
            + "<ol><li><p>패키지: <code>dnf update openssl</code></p></li></ol>"
            + "<blockquote><p>참고</p></blockquote><hr><pre><code>systemctl restart</code></pre>"
            + "<table><tbody><tr><th colspan=\"2\"><p>A</p></th></tr><tr><td>1</td><td>2</td></tr>"
            + "</tbody></table>";
    assertThat(HtmlSanitizer.sanitize(html)).isEqualTo(html);
  }

  @Test
  void removesScriptsEventHandlersAndStyles() {
    assertThat(HtmlSanitizer.sanitize("<p onclick=\"alert(1)\" style=\"color:red\">a</p>"))
        .isEqualTo("<p>a</p>");
    assertThat(HtmlSanitizer.sanitize("<p>a<script>alert(1)</script></p>")).isEqualTo("<p>a</p>");
    assertThat(HtmlSanitizer.sanitize("<svg onload=alert(1)></svg><iframe src=x></iframe>"))
        .isEmpty();
  }

  @Test
  void linksAllowOnlySafeProtocolsAndGetRel() {
    assertThat(HtmlSanitizer.sanitize("<a href=\"https://example.com/a\">x</a>"))
        .isEqualTo(
            "<a href=\"https://example.com/a\" rel=\"noopener noreferrer nofollow\""
                + " target=\"_blank\">x</a>");
    assertThat(HtmlSanitizer.sanitize("<a href=\"javascript:alert(1)\">x</a>"))
        .doesNotContain("javascript")
        .contains(">x</a>");
    assertThat(HtmlSanitizer.sanitize("<a href=\"mailto:sec@example.com\">m</a>"))
        .contains("href=\"mailto:sec@example.com\"");
  }

  @Test
  void removesImagesUntilAttachments() {
    assertThat(
            HtmlSanitizer.sanitize(
                "<p>a<img src=\"data:image/png;base64,AAAA\"><img src=\"https://x/y.png\"></p>"))
        .isEqualTo("<p>a</p>");
  }

  @Test
  void unknownTagsKeepText() {
    assertThat(HtmlSanitizer.sanitize("<h1>제목</h1><div><span>본문</span></div>")).isEqualTo("제목본문");
  }

  @Test
  void nullAndEmptyStay() {
    assertThat(HtmlSanitizer.sanitize(null)).isNull();
    assertThat(HtmlSanitizer.sanitize("")).isEmpty();
  }
}

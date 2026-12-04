package com.vulnops.platform.record;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;

/**
 * html 필드 저장 값 정리 (P-08 §6.6). 허용 목록은 클라이언트 리치 텍스트 편집기 스키마(§6.5)와 같다. 허용 밖 요소는 내용만 남기고 태그를 제거하고, 허용
 * 밖 속성·URL 프로토콜은 지운다. 이미지는 첨부(P-11) 전까지 허용하지 않는다.
 */
public final class HtmlSanitizer {

  static final String LINK_REL = "noopener noreferrer nofollow";

  private static final Safelist SAFELIST =
      new Safelist()
          .addTags(
              "p",
              "br",
              "h2",
              "h3",
              "h4",
              "strong",
              "b",
              "em",
              "i",
              "u",
              "s",
              "code",
              "pre",
              "ul",
              "ol",
              "li",
              "blockquote",
              "hr",
              "a",
              "table",
              "thead",
              "tbody",
              "tr",
              "th",
              "td")
          .addAttributes("a", "href")
          .addProtocols("a", "href", "http", "https", "mailto")
          .addEnforcedAttribute("a", "rel", LINK_REL)
          .addEnforcedAttribute("a", "target", "_blank")
          .addAttributes("ol", "start")
          .addAttributes("th", "colspan", "rowspan")
          .addAttributes("td", "colspan", "rowspan");

  private static final Document.OutputSettings OUTPUT =
      new Document.OutputSettings().prettyPrint(false);

  private HtmlSanitizer() {}

  /** null·빈 값은 그대로. 정리 결과가 공백뿐이면 빈 문자열. */
  public static String sanitize(String html) {
    if (html == null || html.isEmpty()) {
      return html;
    }
    String cleaned = Jsoup.clean(html, "", SAFELIST, OUTPUT);
    return cleaned.isBlank() ? "" : cleaned;
  }
}

package com.vulnops.platform.notification;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 메일 제목·본문의 변수 치환 (P-12 §B.4.2). {@code ${경로}}, {@code ${경로|default:글자}}, {@code ${경로|value}}만 있다.
 * 식, 조건문, 스크립트는 없다.
 */
final class MailTemplate {

  static final int MAX_DEFAULT = 200;

  private static final Pattern PATH =
      Pattern.compile("[a-z_][a-z0-9_]{0,79}(\\.[a-z_][a-z0-9_]{0,79}){0,4}");

  sealed interface Part permits Text, Var {}

  record Text(String text) implements Part {}

  /**
   * @param raw 표시값 대신 저장된 값 ({@code |value})
   * @param fallback 값이 없을 때 쓸 글자 ({@code |default:…}). 없으면 null
   */
  record Var(String path, boolean raw, String fallback) implements Part {

    String root() {
      int dot = path.indexOf('.');
      return dot < 0 ? path : path.substring(0, dot);
    }

    /** 첫 부분을 뺀 나머지 (없으면 빈 값) */
    String rest() {
      int dot = path.indexOf('.');
      return dot < 0 ? "" : path.substring(dot + 1);
    }
  }

  /** 문법 오류. 메시지는 잘못된 변수 */
  static final class SyntaxException extends Exception {
    SyntaxException(String variable) {
      super(variable);
    }
  }

  private final List<Part> parts;

  private MailTemplate(List<Part> parts) {
    this.parts = List.copyOf(parts);
  }

  static final MailTemplate EMPTY = new MailTemplate(List.of());

  static MailTemplate parse(String source) throws SyntaxException {
    if (source == null || source.isEmpty()) {
      return EMPTY;
    }
    List<Part> parts = new ArrayList<>();
    int i = 0;
    StringBuilder text = new StringBuilder();
    while (i < source.length()) {
      int start = source.indexOf("${", i);
      if (start < 0) {
        text.append(source, i, source.length());
        break;
      }
      text.append(source, i, start);
      int end = source.indexOf('}', start + 2);
      if (end < 0) {
        throw new SyntaxException(abbreviate(source.substring(start)));
      }
      if (!text.isEmpty()) {
        parts.add(new Text(text.toString()));
        text.setLength(0);
      }
      parts.add(variable(source.substring(start + 2, end)));
      i = end + 1;
    }
    if (!text.isEmpty()) {
      parts.add(new Text(text.toString()));
    }
    return new MailTemplate(parts);
  }

  private static Var variable(String inside) throws SyntaxException {
    String[] pieces = inside.split("\\|", -1);
    String path = pieces[0].trim();
    if (!PATH.matcher(path).matches()) {
      throw new SyntaxException("${" + abbreviate(inside) + "}");
    }
    boolean raw = false;
    String fallback = null;
    for (int k = 1; k < pieces.length; k++) {
      String m = pieces[k];
      if (m.trim().equals("value") && !raw) {
        raw = true;
      } else if (m.startsWith("default:") && fallback == null) {
        fallback = m.substring("default:".length());
        if (fallback.length() > MAX_DEFAULT) {
          throw new SyntaxException("${" + abbreviate(inside) + "}");
        }
      } else {
        throw new SyntaxException("${" + abbreviate(inside) + "}");
      }
    }
    return new Var(path, raw, fallback);
  }

  private static String abbreviate(String s) {
    return s.length() <= 60 ? s : s.substring(0, 60) + "…";
  }

  List<Var> variables() {
    return parts.stream().filter(Var.class::isInstance).map(Var.class::cast).toList();
  }

  boolean isEmpty() {
    return parts.isEmpty();
  }

  /**
   * @param value 변수 → 넣을 글자 (이미 바꿔 넣을 형태로 만든 값). 빈 값이면 기본값을 쓴다
   * @param text 글자 부분을 바꾸는 함수 (그대로 두려면 identity)
   */
  String render(Function<Var, String> value, Function<String, String> text) {
    StringBuilder out = new StringBuilder();
    for (Part p : parts) {
      switch (p) {
        case Text t -> out.append(text.apply(t.text()));
        case Var v -> {
          String s = value.apply(v);
          out.append(s == null || s.isEmpty() ? (v.fallback() == null ? "" : v.fallback()) : s);
        }
      }
    }
    return out.toString();
  }
}

package com.vulnops.platform.notification;

import com.vulnops.platform.record.RecordData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 알림 정의 {@code sysevent_email_action} 한 건 (P-12 §B.3). 제목·본문은 수신자 언어로 따로 읽는다. */
record Notification(
    UUID sysId,
    String name,
    boolean active,
    boolean mandatory,
    String tableName,
    String sendWhen,
    boolean onInsert,
    boolean onUpdate,
    String frequency,
    List<String> changeFields,
    boolean includeChildren,
    String eventName,
    String condition,
    int weight,
    List<String> users,
    List<String> groups,
    List<String> fields,
    boolean eventParm1,
    boolean eventParm2,
    boolean sendToSelf,
    UUID template,
    List<Variable> variables) {

  static final String TABLE = "sysevent_email_action";
  static final String RECORD = "record";
  static final String EVENT = "event";
  static final String CALLED = "called";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * {@code called} 알림이 받는 변수.
   *
   * @param type {@code string}, {@code integer}, {@code boolean}, {@code date_time}
   */
  record Variable(
      String name, String type, boolean mandatory, String defaultValue, String example) {}

  static Notification of(RecordData r) {
    return new Notification(
        r.sysId(),
        (String) r.get("name"),
        Boolean.TRUE.equals(r.get("active")),
        Boolean.TRUE.equals(r.get("mandatory")),
        blankToNull((String) r.get("table_name")),
        (String) r.get("send_when"),
        Boolean.TRUE.equals(r.get("action_insert")),
        Boolean.TRUE.equals(r.get("action_update")),
        (String) r.get("frequency"),
        list(r.get("change_fields")),
        Boolean.TRUE.equals(r.get("include_children")),
        blankToNull((String) r.get("event_name")),
        blankToNull((String) r.get("condition")),
        r.get("weight") instanceof Integer w ? w : 0,
        list(r.get("recipient_users")),
        list(r.get("recipient_groups")),
        list(r.get("recipient_fields")),
        Boolean.TRUE.equals(r.get("event_parm1")),
        Boolean.TRUE.equals(r.get("event_parm2")),
        Boolean.TRUE.equals(r.get("send_to_self")),
        r.get("template") instanceof UUID t ? t : null,
        variables((String) r.get("variables")));
  }

  /** 쉼표로 나눈 값. 빈 값과 앞뒤 공백은 뺀다 */
  static List<String> list(Object value) {
    if (!(value instanceof String s) || s.isBlank()) {
      return List.of();
    }
    return Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
  }

  /**
   * 변수 선언 JSON. 형식 검사는 {@link NotificationWriteHook}이 저장할 때 한다.
   *
   * @throws IllegalArgumentException 형식이 잘못됐을 때
   */
  static List<Variable> variables(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    JsonNode root = JSON.readTree(json);
    if (!root.isArray()) {
      throw new IllegalArgumentException("variables must be an array");
    }
    List<Variable> out = new ArrayList<>();
    for (JsonNode n : root) {
      if (!n.isObject() || !n.path("name").isString()) {
        throw new IllegalArgumentException("each variable needs a name");
      }
      out.add(
          new Variable(
              n.path("name").asString(),
              n.path("type").isString()
                  ? n.path("type").asString().toLowerCase(Locale.ROOT)
                  : "string",
              n.path("mandatory").asBoolean(false),
              text(n.get("default")),
              text(n.get("example"))));
    }
    return List.copyOf(out);
  }

  private static String text(JsonNode n) {
    return n == null || n.isNull() ? null : n.isString() ? n.asString() : n.toString();
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}

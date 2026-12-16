package com.vulnops.platform.sla;

import com.vulnops.platform.record.RecordData;
import java.util.List;
import java.util.UUID;

/**
 * {@code sys_sla} 레코드 (P-16 §4)
 *
 * @param startField 시작 시각으로 쓸 날짜 필드 (null이면 조건에 맞은 때)
 * @param assigneeField 담당자 필드 (기준점 알림, 없으면 null)
 * @param groupField 담당 그룹 필드 (기준점 알림, 없으면 null)
 * @param notifyGroup 담당자가 비어 있을 때만 그룹 구성원에게 보낸다
 * @param targetField 기한으로 쓸 날짜 필드 (null이면 목표 시간 방식)
 */
record SlaDefinition(
    UUID sysId,
    String name,
    String table,
    boolean active,
    String kind,
    String start,
    String pause,
    String stop,
    boolean cancelWhenUnmatched,
    String startField,
    String targetField,
    long seconds,
    UUID calendar,
    List<Integer> thresholds,
    String assigneeField,
    String groupField,
    boolean notifyAssignee,
    boolean notifyGroup,
    boolean notifyManager) {

  static final String TABLE = "sys_sla";

  static SlaDefinition of(RecordData r) {
    boolean byField = "field".equals(r.get("target_type"));
    List<Integer> thresholds = SlaTerms.parseThresholds((String) r.get("thresholds"));
    return new SlaDefinition(
        r.sysId(),
        (String) r.get("name"),
        (String) r.get("table_name"),
        Boolean.TRUE.equals(r.get("active")),
        (String) r.get("kind"),
        (String) r.get("start_condition"),
        (String) r.get("pause_condition"),
        (String) r.get("stop_condition"),
        !"continue".equals(r.get("on_start_unmatched")),
        blankToNull((String) r.get("start_field")),
        byField ? blankToNull((String) r.get("target_field")) : null,
        byField || r.get("duration_minutes") == null
            ? 0
            : ((Number) r.get("duration_minutes")).longValue() * 60,
        (UUID) r.get("calendar"),
        thresholds == null ? List.of() : thresholds,
        blankToNull((String) r.get("assignee_field")),
        blankToNull((String) r.get("group_field")),
        Boolean.TRUE.equals(r.get("notify_assignee")),
        Boolean.TRUE.equals(r.get("notify_group")),
        Boolean.TRUE.equals(r.get("notify_manager")));
  }

  /** 기준점 알림을 받을 사람을 정했는지 */
  boolean notifies() {
    return notifyAssignee || notifyGroup || notifyManager;
  }

  boolean byField() {
    return targetField != null;
  }

  SlaTerms terms(WorkCalendar calendar) {
    return new SlaTerms(name, kind, byField(), seconds, thresholds, calendar);
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}

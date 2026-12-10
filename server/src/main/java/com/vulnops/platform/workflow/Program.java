package com.vulnops.platform.workflow;

import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * 게시한 정의의 실행 형태 (P-13 §14.1). 단계·스텝 트리를 명령 목록으로 펼치고, 실행은 명령 위치({@code sys_workflow_run.position})만
 * 기억한다. 같은 버전의 정의는 바뀌지 않으므로 위치도 버전 안에서 고정이다. 끝 위치({@code code.size()})에 오면 완료다.
 */
record Program(Trigger trigger, List<Variable> variables, List<Instruction> code) {

  static final String RECORD_CREATED = "record_created";
  static final String RECORD_UPDATED = "record_updated";
  static final String RECORD_CREATED_OR_UPDATED = "record_created_or_updated";
  static final String MANUAL = "manual";
  static final String API = "api";

  static final Set<String> TRIGGER_TYPES =
      Set.of(RECORD_CREATED, RECORD_UPDATED, RECORD_CREATED_OR_UPDATED, MANUAL, API);

  Program {
    variables = List.copyOf(variables);
    code = List.copyOf(code);
  }

  /**
   * @param table 대상 테이블. {@code api}는 비울 수 있다
   * @param roles {@code manual}·{@code api}를 시작할 수 있는 Role. 비우면 admin만
   */
  record Trigger(
      String type,
      String table,
      String condition,
      boolean includeChildren,
      String frequency,
      List<String> changeFields,
      String ifRunning,
      String source,
      List<String> roles) {

    Trigger {
      changeFields = List.copyOf(changeFields);
      roles = List.copyOf(roles);
    }

    boolean onRecord() {
      return RECORD_CREATED.equals(type)
          || RECORD_UPDATED.equals(type)
          || RECORD_CREATED_OR_UPDATED.equals(type);
    }

    boolean onInsert() {
      return RECORD_CREATED.equals(type) || RECORD_CREATED_OR_UPDATED.equals(type);
    }

    boolean onUpdate() {
      return RECORD_UPDATED.equals(type) || RECORD_CREATED_OR_UPDATED.equals(type);
    }

    boolean startable() {
      return MANUAL.equals(type) || API.equals(type);
    }
  }

  record Variable(String name, String type, boolean mandatory) {}

  sealed interface Instruction {}

  /** 단계에 들어간다. 스텝 기록을 남기지 않는다 */
  record Stage(String id, String label) implements Instruction {}

  /**
   * @param inputs 치환 전 입력
   */
  record Action(String id, String action, JsonNode inputs, boolean runAsSystem)
      implements Instruction {}

  /**
   * @param branches 순서대로 검사해 맞는 첫 가지로 간다
   * @param elseTarget 맞는 가지가 없을 때 갈 위치
   */
  record If(String id, List<Branch> branches, int elseTarget) implements Instruction {
    If {
      branches = List.copyOf(branches);
    }
  }

  /**
   * @param conditions 값 비교 (recordCondition이 없을 때)
   * @param recordCondition 대상 레코드의 Encoded Query
   */
  record Branch(String match, List<Comparison> conditions, String recordCondition, int target) {
    Branch {
      conditions = List.copyOf(conditions);
    }
  }

  record Comparison(String value, String operator, String compare) {}

  /** 가지가 끝나면 if 다음으로 */
  record Jump(int target) implements Instruction {}

  /**
   * @param state {@code completed} 또는 {@code cancelled}
   */
  record End(String id, String state) implements Instruction {}
}

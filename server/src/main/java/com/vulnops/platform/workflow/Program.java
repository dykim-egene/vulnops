package com.vulnops.platform.workflow;

import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * 게시한 정의의 실행 형태 (P-13 §14.1). 단계·스텝 트리를 명령 목록으로 펼치고, 실행은 명령 위치({@code sys_workflow_run.position})만
 * 기억한다. 같은 버전의 정의는 바뀌지 않으므로 위치도 버전 안에서 고정이다. 끝 위치({@code code.size()})에 오면 완료다.
 */
record Program(
    Trigger trigger,
    List<Variable> variables,
    List<Instruction> code,
    List<String> protectedFields) {

  static final String RECORD_CREATED = "record_created";
  static final String RECORD_UPDATED = "record_updated";
  static final String RECORD_CREATED_OR_UPDATED = "record_created_or_updated";
  static final String MANUAL = "manual";
  static final String API = "api";

  /** 다른 워크플로우의 subflow 스텝으로만 시작한다 (M8.4d-2b) */
  static final String SUBFLOW = "subflow";

  /** 일정에 따라 시작한다. 테이블이 있으면 조건에 맞는 레코드마다 (M8.4d-3a) */
  static final String SCHEDULED = "scheduled";

  /** 이벤트(P-12)가 나뉠 때 시작한다 (M8.4d-3a) */
  static final String EVENT = "event";

  /** SLA 기준점에 닿을 때 시작한다 (M8.5c-1) */
  static final String SLA = "sla";

  /** 사용자 정의 액션의 실행 (워크플로우 정의에는 쓸 수 없다, M8.4d-4a) */
  static final String ACTION = "action";

  /** 사용자 정의 액션 프로그램의 트리거 */
  static final Trigger ACTION_TRIGGER =
      new Trigger(
          ACTION,
          null,
          null,
          false,
          "on_match",
          List.of(),
          "skip",
          "all",
          List.of(),
          List.of(),
          null,
          null,
          null,
          0);

  /** 예약 트리거가 한 회차에 시작하는 레코드 상한 */
  static final int MAX_SCHEDULED_RECORDS = 1000;

  static final Set<String> TRIGGER_TYPES =
      Set.of(
          RECORD_CREATED,
          RECORD_UPDATED,
          RECORD_CREATED_OR_UPDATED,
          MANUAL,
          API,
          SUBFLOW,
          SCHEDULED,
          EVENT,
          SLA);

  Program {
    variables = List.copyOf(variables);
    code = List.copyOf(code);
    protectedFields = List.copyOf(protectedFields);
  }

  /** 스텝 id로 명령 위치 (없으면 -1) */
  int positionOf(String stepId) {
    for (int i = 0; i < code.size(); i++) {
      if (code.get(i) instanceof Waiting w && w.id().equals(stepId)) {
        return i;
      }
    }
    return -1;
  }

  /**
   * @param table 대상 테이블. {@code api}는 비울 수 있다
   * @param roles {@code manual}·{@code api}를 시작할 수 있는 Role. 비우면 admin만
   * @param outputs {@code subflow}: 끝날 때 부른 쪽에 돌려줄 변수 이름
   * @param schedule {@code scheduled}: 일정 값 (P-12 예약 작업과 같은 필드: {@code schedule}, {@code run_time},
   *     {@code days_of_week}, {@code day_of_month}, {@code interval_minutes}, {@code run_at},
   *     {@code time_zone}). 시간대가 비면 테넌트 시간대로 계산한다
   * @param event {@code event}: 이벤트 이름
   * @param sla {@code sla}: SLA 정의 이름
   * @param at {@code sla}: 기준점(%)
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
      List<String> roles,
      List<String> outputs,
      Map<String, Object> schedule,
      String event,
      String sla,
      int at) {

    Trigger {
      changeFields = List.copyOf(changeFields);
      roles = List.copyOf(roles);
      outputs = List.copyOf(outputs);
      schedule =
          schedule == null
              ? null
              : java.util.Collections.unmodifiableMap(new java.util.HashMap<>(schedule));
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
  /**
   * @param values 들어갈 때 대상 레코드에 저장할 값 (없으면 null)
   */
  record Stage(String id, String label, JsonNode values) implements Instruction {}

  /** 다음 위치: {@code -1}이면 다음 명령 */
  static final int NEXT = -1;

  /** 사람·결재를 기다리는 스텝 */
  sealed interface Waiting extends Instruction {
    String id();
  }

  /**
   * 작업 (P-13 §6.1·§14.3)
   *
   * @param completeWhen 대상 레코드가 이 조건에 맞으면 결과 {@code condition}으로 완료 (없으면 null)
   * @param due 기한 (없으면 null, M8.4d-3b)
   */
  record UserTask(
      String id,
      String label,
      JsonNode assignee,
      List<Outcome> outcomes,
      String completeWhen,
      Due due)
      implements Waiting {
    UserTask {
      outcomes = List.copyOf(outcomes);
    }

    Outcome outcome(String outcomeId) {
      return outcomes.stream().filter(o -> o.id().equals(outcomeId)).findFirst().orElse(null);
    }
  }

  /**
   * 작업 기한 (P-13 §6.1, M8.4d-3b). 지나면 {@code action}: {@code notify}(알림을 담당자·그룹에), {@code
   * reassign}(담당자 다시 지정), {@code go_to_stage}(결과 {@code overdue}로 끝내고 단계 이동)
   *
   * @param afterHours 작업을 만든 뒤 시간 (field와 하나만)
   * @param calendar afterHours를 셀 업무 시간표 이름 (null이면 24시간 기준)
   * @param field 대상 레코드의 날짜·날짜시간 필드
   * @param notification {@code notify}: 알림 이름
   * @param assignee {@code reassign}: 담당자 지정
   * @param target {@code go_to_stage}: 단계 위치
   */
  record Due(
      Integer afterHours,
      String calendar,
      String field,
      String action,
      String notification,
      JsonNode assignee,
      int target) {}

  /** 하위 작업 상한 */
  static final int MAX_SUB_TASKS = 50;

  /**
   * {@code sub_tasks} (P-13 §6.1, M8.4d-3b): 다른 테이블에 레코드를 만들고 {@code completeWhen}에 모두({@code all})
   * 또는 하나({@code any})가 맞을 때까지 기다린다. 출력 {@code sys_ids}·{@code completed}
   *
   * @param records 레코드마다 치환 전 값
   * @param parentField 대상 레코드를 넣을 참조 필드 (없으면 null)
   */
  record SubTasks(
      String id,
      String table,
      List<JsonNode> records,
      String parentField,
      String completeWhen,
      String mode)
      implements Waiting {
    SubTasks {
      records = List.copyOf(records);
    }
  }

  /**
   * 작업 결과
   *
   * @param target 이동할 단계의 위치 또는 {@link #NEXT}
   * @param chooseGroups 다음 담당자를 고르면 고를 수 있는 그룹 이름(비면 아무 그룹·사용자), 고르지 않으면 null
   */
  record Outcome(
      String id,
      String label,
      List<String> mandatoryFields,
      boolean commentRequired,
      JsonNode values,
      int target,
      boolean assignToMe,
      List<String> chooseGroups) {
    Outcome {
      mandatoryFields = List.copyOf(mandatoryFields);
      chooseGroups = chooseGroups == null ? null : List.copyOf(chooseGroups);
    }
  }

  /**
   * 결재 (P-13 §6.2)
   *
   * @param template 결재 양식 이름
   * @param chosen 차수 → 담당자 지정
   * @param results {@code approved} / {@code rejected} / {@code withdrawn} → 결과 처리
   */
  record Approval(String id, String template, JsonNode chosen, Map<String, ResultStep> results)
      implements Waiting {
    Approval {
      results = Map.copyOf(results);
    }
  }

  /** 결재 결과 처리 */
  record ResultStep(JsonNode values, int target) {}

  /** 앞 단계로 되돌아가기 */
  record GoTo(String id, String stage, int target) implements Instruction {}

  /**
   * @param inputs 치환 전 입력
   * @param onError 스텝이 실패했을 때 (P-13 §7.3)
   */
  record Action(String id, String action, JsonNode inputs, boolean runAsSystem, ErrorPolicy onError)
      implements Instruction {}

  /**
   * 스텝 오류 처리 (P-13 §7.3, M8.4d-1)
   *
   * @param mode {@code stop}(기본) / {@code continue}(출력 {@code error}에 이유를 담고 계속) / {@code retry}
   * @param attempts 재시도를 포함한 최대 시도 횟수 (retry)
   * @param intervalSeconds 재시도 간격 (retry)
   */
  record ErrorPolicy(String mode, int attempts, int intervalSeconds) {
    static final String STOP = "stop";
    static final String CONTINUE = "continue";
    static final String RETRY = "retry";
    static final ErrorPolicy DEFAULT = new ErrorPolicy(STOP, 1, 0);
  }

  /**
   * {@code try} 블록 시작: 안의 스텝이 처리하지 못한 오류를 내면 {@code catchTarget}으로 간다 (P-13 §7.3)
   *
   * @param catchTarget 오류가 났을 때 갈 위치 ({@code catch} 스텝의 시작)
   */
  record TryStart(String id, int catchTarget) implements Instruction {}

  /** {@code try} 블록 끝: 오류 없이 지나면 {@code catch}를 건너뛴다 */
  record TryEnd(String id, int target) implements Instruction {}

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

  /** 반복 상한 (P-13 §8) */
  static final int MAX_ITEMS = 500;

  static final int MAX_UNTIL = 100;

  /**
   * {@code for_each} 한 회차 시작 (M8.4d-2). 처음 오면 목록을 정하고, 올 때마다 다음 항목을 출력 {@code item}·{@code index}에
   * 담는다. 항목이 끝나면 {@code end}로 간다
   *
   * @param items 치환 전 목록 ({@code {{…}}})
   */
  record ForEach(String id, String items, int end) implements Instruction {}

  /** 반복 본문 끝: 반복 시작({@code target})으로 돌아간다 */
  record Loop(String id, int target) implements Instruction {}

  /** {@code until} 시작: 회차를 센다 */
  record UntilStart(String id) implements Instruction {}

  /**
   * {@code until} 본문 끝: 조건에 맞으면 다음으로, 아니면 본문 시작({@code start})으로
   *
   * @param condition 조건 (위치는 쓰지 않는다)
   */
  record UntilCheck(String id, Branch condition, int start) implements Instruction {}

  /** 갈래 수 상한 (P-13 §8) */
  static final int MAX_BRANCHES = 10;

  /**
   * {@code parallel} (M8.4d-2b): 갈래마다 자식 실행을 만들어 {@code starts}부터 실행하고, 모두({@code all}) 또는
   * 하나({@code any})가 끝나면 {@code end}로 간다. 출력 {@code first}(먼저 끝난 갈래 순서)·{@code completed}
   *
   * @param stepIds 갈래마다 그 안의 스텝 id (끝난 갈래의 출력만 부모로 합친다)
   */
  record Parallel(String id, String mode, List<Integer> starts, List<Set<String>> stepIds, int end)
      implements Waiting {
    Parallel {
      starts = List.copyOf(starts);
      stepIds = stepIds.stream().map(Set::copyOf).toList();
    }
  }

  /** 갈래 끝: 자식 실행이 여기에 오면 완료 */
  record BranchEnd(String id) implements Instruction {}

  /**
   * {@code subflow} (M8.4d-2b): 트리거가 {@code subflow}인 게시 워크플로우를 자식 실행으로 시작하고 끝나면 그 출력 변수를 받는다
   *
   * @param workflow 부를 워크플로우 이름
   * @param inputs 치환 전 입력 (변수 이름 → 값)
   */
  record Subflow(String id, String workflow, JsonNode inputs) implements Waiting {}

  /**
   * {@code custom_action} (M8.4d-4a): 게시한 사용자 정의 액션의 그 버전을 자식 실행으로 실행하고 끝나면 출력을 받는다
   *
   * @param action 액션 이름
   * @param version 워크플로우를 게시할 때 고정한 액션 버전 번호
   * @param inputs 치환 전 입력 (입력 이름 → 값)
   */
  record CallAction(String id, String action, int version, JsonNode inputs) implements Waiting {}

  /**
   * 사용자 정의 액션 프로그램의 끝: 출력 값을 정해 context의 {@code outputs}에 둔다
   *
   * @param outputs 출력 이름 → 치환 전 값
   */
  record ActionEnd(JsonNode outputs) implements Instruction {}

  /**
   * 기다리기 (M8.4d-2). 출력 {@code timed_out}
   *
   * @param mode {@code duration} / {@code field} / {@code condition} / {@code event}
   * @param seconds 기다릴 시간 (duration)
   * @param calendar seconds를 셀 업무 시간표 이름 (null이면 24시간 기준)
   * @param field 대상 레코드의 날짜·시간 필드 (field)
   * @param condition 대상 레코드의 Encoded Query (condition)
   * @param event 같은 레코드에 일어날 이벤트 이름 (event)
   * @param timeoutSeconds 조건·이벤트를 기다리는 최대 시간
   */
  record Wait(
      String id,
      String mode,
      int seconds,
      String calendar,
      String field,
      String condition,
      String event,
      int timeoutSeconds)
      implements Waiting {}

  /**
   * @param state {@code completed} 또는 {@code cancelled}
   */
  record End(String id, String state) implements Instruction {}
}

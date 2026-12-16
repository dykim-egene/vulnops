# P-13: 워크플로우

> 상태: APPROVED (2026-12-08 전면 개정) · 마일스톤: M8.4 · 선행: P-12 작업 큐(M8.2)·알림 메일(M8.3), P-23 결재(M8.3a) · 참조: ADR-011, P-03 §5, P-05, P-06, P-07, P-08, P-10 §6(Outbound REST), A-01 §3
> 명칭: 서비스나우 고유 명칭 대체는 M12(ADR-007)에서 한다.

## 1. 목적
업무가 들어와서 끝날 때까지의 흐름을 관리자가 화면에서 설계하고, 시험하고, 게시하고, 운영한다. 장애, 서비스 요청, 변경, 지식 문서 검토, 위험 수용이 모두 이 기능을 쓴다.

| 구성 요소 | 설명 |
|---|---|
| **트리거** | 언제 시작하는가 (§4) |
| **단계(Stage)** | 사용자에게 보이는 큰 진행 상태. 예: 등록 → 접수 → 처리 → 종료 (§5) |
| **스텝(Step)** | 단계 안에서 실행하는 일. 사람 작업, 결재 요청, 액션, 흐름 제어 (§6~§8) |
| **액션(Action)** | 다시 쓸 수 있는 동작. 기본 액션과 사용자 정의 액션 (§7) |
| **버전** | 초안 → 게시. 실행은 게시한 버전으로만 한다 (§9) |
| **실행(Run)** | 레코드 하나에 대한 진행 기록 (§11) |

## 2. 서비스나우와 비교
비교 대상은 Workflow Studio(Flow Designer, Action Designer, Playbook)다. `*`는 공식 문서에서 이번에 확인하지 못해 일반적으로 알려진 내용으로 적은 것이다.

| 영역 | 서비스나우 | 첫 초안 | 이 spec |
|---|---|---|---|
| 레코드 트리거 | 생성·수정·둘 다, 조건, 하위 테이블, 실행 빈도 | 조건만 | 같음 (§4.1) |
| 예약 트리거 | 매일·매주·매월·반복·한 번 | 없음 | 같음 (§4.2) |
| 앱 트리거 | 카탈로그, SLA, 수신 메일, 지식관리, 원격 테이블 | 없음 | 카탈로그(M15)·SLA(M8.5). 지식관리는 레코드 트리거로 대신. 수신 메일·원격 테이블은 제외 |
| 진행 단계 | Playbook의 Stage와 Activity | 없음 | 워크플로우 하나에 단계와 자동화를 함께 정의 (§5) |
| 사람 작업 | 작업 생성 후 대기*, Playbook의 대화형 Activity | 없음 | 폼 버튼으로 완료, 하위 작업 생성 (§6.1) |
| 담당자 지정 | 할당 규칙*, 흐름에서 값 지정 | 승인자만 | 고정·동적·규칙·실행 중 선택 (§6.3) |
| 승인 | 승인 요청 액션*, 조합 규칙* | 한 명·모두 | 독립된 결재 기능에 요청하고 결과를 받음 (§6.2, P-23) |
| 흐름 제어 | If, 결정표, For each, Until, 병렬, 대기, Try, 되돌아가기, 하위 흐름 | If만 | 결정표·동적 흐름을 뺀 전부 (§8) |
| 사용자 정의 액션 | 입력·스텝·출력, 스크립트, REST(Integration Hub 필요) | 없음 | 같음. REST는 기본 포함 (§7.2) |
| 외부 시스템 커넥터 묶음 | Integration Hub Spoke* | 없음 | 제외. REST 메시지(P-10)와 사용자 정의 액션으로 구성 |
| 데이터 전달 | Data pill | 없음 | 같은 개념의 값 선택기 (§3.2) |
| 초안·게시 | 액션은 초안·게시, 흐름은 초안·활성화. 초안 액션이 있으면 활성화 불가 | 없음 | 흐름과 액션 모두 초안·게시·버전 (§9) |
| 시험 | Test 버튼으로 실행하고 상세 기록을 남김 | 없음 | **데이터를 바꾸지 않는 모의 실행**, 저장한 시험, 실제 실행 시험 (§10) |
| 실행 기록 | 실행마다 상세 기록 | 간단한 로그 | 스텝별 입력·출력·시간·오류, 재시도 (§11) |
| 실행 권한 | 시작한 사용자 또는 system | system 고정 | 시작한 사용자 또는 지정 사용자. 스크립트는 system 불가 (ADR-011) |
| AI로 흐름 작성 | 있음* | 없음 | 제외 |

## 3. 정의
### 3.1 구조
정의는 JSON 하나이며 편집 화면이 만든다. 단계는 순서대로, 스텝은 트리 구조로 둔다.
```json
{
  "trigger": { "type": "record_created", "table": "incident", "condition": "active=true" },
  "variables": [{ "name": "ticket_id", "type": "string" }],
  "stages": [
    { "id": "registered", "label": "Registered", "enter_values": { "state": 1 }, "steps": [
      { "id": "assign", "type": "action", "action": "assign",
        "inputs": { "method": "rule", "fallback_group": "Service Desk" } },
      { "id": "notify", "type": "action", "action": "send_notification",
        "inputs": { "notification": "incident.assigned", "to": ["{{record.assignment_group}}"] } }
    ] },
    { "id": "accepted", "label": "Accepted", "enter_values": { "state": 2 }, "steps": [
      { "id": "accept", "type": "user_task", "assignee": { "type": "field", "value": "assignment_group" },
        "outcomes": [{ "id": "accept", "label": "Accept", "assign_to_me": true },
                     { "id": "return", "label": "Return", "comment_required": true, "go_to_stage": "registered" }] }
    ] }
  ]
}
```
### 3.2 값 전달
- 스텝의 입력에 앞에서 나온 값을 넣는다: `trigger.record`(시작 시점 값), `trigger.previous`, `record`(현재 값), `steps.{id}.{출력}`, `variables.{이름}`, `run`(시작한 사람·시각)
- 편집 화면은 그 위치에서 쓸 수 있는 값만 타입과 함께 보여 준다. 뒤 스텝이나 다른 병렬 분기의 값은 고를 수 없다
- `{{…}}`는 값 치환만 한다. 식을 계산하지 않으며 계산은 스크립트 액션으로 한다
- 비밀 필드(`password`, `password2`)는 선택·저장·기록하지 않는다

### 3.3 테이블
| 테이블 | 종류 | 내용 |
|---|---|---|
| `sys_workflow` | 메타데이터 | name, table_name, description, active, current_version, run_as, order |
| `sys_workflow_version` | 메타데이터, 변경 불가 | workflow, version, definition, notes, published_by, published_on |
| `sys_workflow_draft` | 운영 (이관 안 함) | workflow 또는 action, definition, 편집자 |
| `sys_workflow_action` / `_action_version` | 메타데이터 | 사용자 정의 액션과 게시한 버전 |
| `sys_assignment_rule` | 메타데이터 | table_name, condition, order, group, 담당자 선택 방식 |
| `sys_workflow_test` | 메타데이터 | 저장한 시험: 입력, 사람의 선택, 외부 응답, 기대 결과 |
| `sys_workflow_run` / `_step_run` | 운영 | 실행과 스텝 기록 |
| `sys_workflow_task` | 운영 | 사람 작업: 담당자·그룹, 상태, 결과, 의견, 기한 |
- 결재 테이블은 P-23
- 운영 테이블은 엔진만 쓴다 (Table API 쓰기 403)

## 4. 트리거
### 4.1 레코드
- 테이블, 생성 / 수정 / 생성 또는 수정, 조건(조건 빌더), 하위 테이블 포함 여부(기본 포함)
- 실행 빈도 (수정일 때)
  | 값 | 시작하는 때 |
  |---|---|
  | `on_match` (기본) | 조건에 맞지 않다가 맞게 될 때 |
  | `on_change` | 지정한 필드가 바뀌고 조건에 맞을 때 |
  | `first_only` | 레코드마다 처음 한 번 |
  | `every` | 조건에 맞는 저장마다 |
- 같은 레코드에 같은 워크플로우가 진행 중이면 건너뛴다(기본). 이전 실행 취소 후 시작, 함께 실행도 고를 수 있다
- 화면 저장만 / 연계 호출만 / 모두, 특정 Role의 저장만으로 좁힐 수 있다

### 4.2 그 밖
| 트리거 | 설명 | 시점 |
|---|---|---|
| 수동 | 폼 버튼. 조건·Role에 맞는 사용자에게만 보인다 | M8.4 |
| API·스크립트 | `POST /workflow/{id}/start`, `gs.startWorkflow()` | M8.4 |
| 예약 | 매일·매주·매월·간격·한 번, 시간대 지정. 조건에 맞는 레코드마다 실행할 수 있다. 실행 사용자 필수 | M8.4 |
| 이벤트 | P-12 이벤트 이름 | M8.4 |
| SLA | 경과 비율, 초과 | M8.5 |
| 카탈로그 요청 | 카탈로그 항목에 워크플로우 연결 | M15 |

### 4.3 순환 방지
워크플로우가 바꾼 레코드도 다른 워크플로우를 시작할 수 있다. 시작 관계를 기록해 깊이 5를 넘으면 시작하지 않고 오류로 남긴다.

## 5. 단계(Stage)
- 단계마다 이름, 들어갈 때 바꿀 필드(`enter_values`, 예: `state`), 스텝, 목표 시간(표시용. 측정은 P-16)
- 폼 상단에 진행 표시줄: 지난 단계(처리자·시각), 현재 단계(담당자·경과 시간), 남은 단계. 반려·취소·오류도 구분한다
- 목록에 현재 단계 컬럼을 넣을 수 있다
- 되돌아가기: 스텝이나 작업 결과에서 이전 단계를 고른다. 실행당 최대 횟수(기본 10)를 두고 이전 기록은 남긴다
- 보호 필드: 진행 중에는 지정한 필드(예: `state`)를 워크플로우로만 바꾼다. 직접 저장하면 409. 화면·REST·스크립트 모두 같다

## 6. 사람이 하는 일
### 6.1 작업 (`user_task`)
- 담당자가 끝낼 때까지 기다린다. 결과마다 폼 버튼 하나가 생긴다 (예: 접수 / 반려, 처리 완료 / 이관)
- 결과별 설정: 이름, 필수 입력 필드, 의견 필수, 바꿀 필드, 이동할 단계, 나를 담당자로 지정
- 그룹에 할당하면 구성원 누구나 가져가서(접수) 처리한다. 담당자 변경은 현재 담당자, 그룹 관리자, admin
- 버튼 대신 레코드 조건(예: `state=3`)으로 완료할 수도 있다
- 하위 작업: 다른 테이블에 작업 레코드를 여러 건 만들고 모두 또는 하나가 끝날 때까지 기다린다 (서비스 요청 이행용)
- 기한: 시작 후 N시간 또는 날짜 필드. 지나면 알림, 담당자 변경, 다른 단계로 이동 중 선택

### 6.2 결재 (`approval`)
- 승인·반려는 워크플로우가 처리하지 않고 **결재 기능(P-23)에 요청한다.** 결재선, 결재 규칙, 결재함, 기한은 P-23이 맡는다
- 스텝 설정: 결재 양식, 양식에서 "요청할 때 선택"으로 둔 결재자, 결과별 이동과 바꿀 필드(`on_approved` / `on_rejected` / `on_withdrawn`)
- 결과가 나올 때까지 기다린다. 결과의 필드 변경은 결정과 같은 트랜잭션에서 적용한다 (ADR-011 결정 2)
- 출력: 결과, 결재 문서, 마지막 결재자, 의견
- 워크플로우를 취소하면 진행 중인 결재도 취소한다
- 시작한 사람이 결재 요청자가 된다. 예약처럼 시작한 사람이 없으면 실행 사용자가 요청자다

### 6.3 담당자 지정 (결재자 지정도 같은 부품을 쓴다)
| 방식 | 설명 |
|---|---|
| 고정 | 사용자 또는 그룹을 직접 선택 |
| 동적: 필드 | `assignment_group`, `requested_by.manager`처럼 레코드가 가리키는 사람·그룹 |
| 동적: Role | Role을 가진 사용자 |
| 동적: 규칙 | `sys_assignment_rule`을 순서대로 검사해 처음 맞는 그룹 사용. 예: 분류=네트워크 → 네트워크팀 |
| 동적: 스크립트 | 사용자 정의 액션의 출력 |
| 수동 | 앞 작업의 담당자가 완료할 때 다음 담당자를 선택. 선택할 수 있는 그룹을 제한할 수 있다 |
- 그룹에서 개인을 고르는 방식: 그룹에만 할당(기본) / 진행 중 작업이 가장 적은 사람
- 찾지 못하면 예비 그룹에 할당한다. 작업은 예비 그룹을 반드시 지정해야 게시할 수 있다
- 이관을 위해 사용자는 `user_name`, 그룹은 이름으로 저장한다. 대상 환경에 없으면 Preview에서 경고한다

## 7. 액션
### 7.1 기본 액션
| 분류 | 액션 |
|---|---|
| 레코드 | 조회(한 건·목록), 생성, 변경, 삭제, 하위 작업 생성 |
| 담당·알림 | 담당자 지정, 알림 전송(따로 관리하는 알림을 골라 호출, P-12 §B.5), 작업노트 추가(M8.1 이후) |
| 연동 | REST 호출(`sys_rest_message` 함수), 이벤트 발생, Script Include 호출 |
| 로직 | 스크립트, 변수 설정, 로그 |

- REST 호출: 허용 호스트·자격증명·SSRF 차단은 P-10 §6을 그대로 쓴다. 출력은 상태 코드, 본문, JSON에서 뽑은 값. 실행과 스텝으로 만든 `Idempotency-Key` 헤더를 붙인다
- 스크립트: 함수 본문에 `inputs`, `outputs`를 준다. 한 트랜잭션, 기본 10초(최대 60초). 안에서 `RestMessage`는 쓸 수 없다. 외부 호출은 REST 액션으로 분리해 DB 연결을 잡고 기다리지 않게 한다

### 7.2 사용자 정의 액션
- 입력(이름·타입·필수·기본값·선택값) → 스텝(기본 액션의 조합) → 출력. 예: "Jira 티켓 생성" = 본문 만드는 스크립트 → REST 호출 → 티켓 번호 추출
- 따로 시험하고 게시한다. 워크플로우는 게시한 액션 버전을 쓰고, 새 버전으로 바꾸려면 워크플로우를 다시 게시한다
- 사용 중인 워크플로우 목록을 보여 주고, 사용 중이면 삭제할 수 없다

### 7.3 오류 처리
- 스텝별: 중단(기본) / 무시하고 계속 / 재시도(횟수·간격). 쓰기 성격의 REST(POST·PATCH)는 "다시 보내도 안전함"을 켜야 자동 재시도한다
- `try` 블록은 오류가 나면 지정한 스텝을 실행한다
- 처리하지 못한 오류는 실행을 `error`로 멈추고 워크플로우 관리자에게 알린다. 대상 레코드는 그대로다

## 8. 흐름 제어
| 종류 | 설명 | 제한 |
|---|---|---|
| `if` / `switch` | 조건 분기 | |
| `for_each` | 조회한 목록을 하나씩 처리 | 500건 |
| `until` | 조건에 맞을 때까지 반복 | 100회 |
| `parallel` | 여러 갈래를 함께 진행하고 모두 또는 하나가 끝나면 계속 | 10갈래 |
| `wait` | 일정 시간 / 날짜 필드 시각 / 레코드 조건 / 이벤트. 조건·이벤트 대기는 최대 시간 필수 | |
| `subflow` | 입력·출력이 있는 다른 워크플로우 호출 | 깊이 5 |
| `try` | 오류 처리 (§7.3) | |
| `go_to_stage` / `end` | 단계 이동, 종료(완료·취소) | |
- 실행 하나의 스텝은 최대 2,000개. 업무 시간 기준 대기는 P-16의 업무 시간표가 생긴 뒤 추가한다

## 9. 게시와 버전
```
초안 ──검사·시험──▶ 게시(v1) ──새 초안──▶ 게시(v2) …   / 사용 중지
```
- 저장은 초안만 바꾼다. 운영 중인 버전에는 영향이 없다. 두 사람이 같은 초안을 고치면 나중 저장은 409
- 게시 조건: ① 검사 통과(없는 필드·그룹·액션, 닿을 수 없는 스텝, 예비 그룹 누락, 구문 오류) ② 저장한 시험 통과(시험이 있을 때) ③ 변경 내용 입력
- 게시 전 이전 버전과 차이를 보여 준다. 게시한 버전은 고치거나 지울 수 없다
- 진행 중인 실행은 시작할 때의 버전으로 끝난다. 새 실행부터 새 버전을 쓴다
- 되돌리기: 이전 버전을 새 버전 번호로 다시 게시한다
- 사용 중지: 새로 시작하지 않고 진행 중인 실행은 계속한다. 진행 중인 실행을 모두 취소하는 것은 별도 동작이다
- 이관: 게시한 버전과 시험만 Update Set에 캡처한다

## 10. 시험
| 방식 | 데이터 | 외부 호출·메일 | 쓰임 |
|---|---|---|---|
| **모의 실행** | 실행 후 항상 롤백 | 정해 둔 응답으로 대신 | 초안을 안전하게 확인. 운영에서도 가능 |
| **저장한 시험** | 위와 같음 | 위와 같음 | 입력과 기대 결과를 저장해 게시 전에 자동 실행 |
| **실제 실행 시험** | 실제로 바뀜 | 실제 호출. 메일은 시험하는 사람에게만 | DEV에서 연동 확인 |
- 모의 실행은 기존 레코드나 입력한 값으로 시작한다. 작업 결과와 결재 결과는 시험하는 사람이 고르고(결재 문서는 만들지 않는다), 대기는 건너뛴다
- 결과: 지나간 경로를 그림에 표시하고 스텝별 입력·출력·바뀔 필드·보낼 메일 미리보기를 보여 준다
- 기대 결과: 지나간 단계, 마지막 필드 값, 선택한 결과별 경로
- 모의 실행은 시험하는 사람의 권한을 넘는 데이터를 보여 주지 않는다. 최대 30초
- 실제 실행 시험은 속성 `vulnops.workflow.live_test_enabled`(기본 false)로 켠다
- 액션도 입력을 넣어 따로 시험한다

## 11. 실행 관리
- 상태: `running`, `waiting`, `completed`, `cancelled`, `error`, `needs_check`(외부 호출의 성공 여부를 알 수 없음)
- 목록: 워크플로우·상태·단계·레코드·기간으로 검색
- 상세: 그림 위의 경로, 스텝별 상태·입력·출력·소요 시간·오류·실행 사용자·버전. 값은 스텝당 64KB까지
- 조작: 실패한 스텝부터 재시도, 건너뛰기, 취소, 담당자 변경. 이유를 입력하고 감사에 남긴다
- 레코드를 삭제하면 진행 중인 실행을 취소한다. 끝난 실행은 보존 기간(기본 180일) 뒤 삭제하고 결재 기록은 남긴다

## 12. 화면
| 화면 | 내용 |
|---|---|
| 워크플로우 목록 | 이름, 테이블, 트리거, 상태(초안·게시·중지), 버전, 진행 중·오류 건수, 복사·중지 |
| 설계 | 왼쪽: 트리거와 단계별 스텝 카드(끌어서 이동, 키보드 지원). 오른쪽: 선택한 스텝 설정과 값 선택기. 위: 저장·검사·시험·게시. 흐름 그림은 자동으로 그리는 읽기 전용 |
| 액션 목록·편집 | 입력·스텝·출력, 시험, 게시 |
| 할당 규칙 | 범용 목록·폼 |
| 실행 목록·상세 | §11 |
| 내 작업 | 나와 내 그룹의 대기 건, 처리한 건, 대기 건수 표시. 결재는 결재함(P-23) |
| 업무 폼 | 진행 표시줄, 작업 버튼, 결재 문서 링크, 진행 기록 탭 |
- 설계 화면은 이미 쓰는 `@dnd-kit`으로 만들고 새 그림 라이브러리는 넣지 않는다. 자유 배치 캔버스보다 단계 순서가 분명하고 키보드로 쓰기 쉽다
- 단계·버튼 이름은 `sys_ui_message`로 번역한다 (P-19)

## 13. 권한
| 할 일 | 필요한 Role |
|---|---|
| 초안 작성·모의 실행·실행 조회 | `workflow_admin` (신규) |
| 스크립트가 든 스텝·액션 편집 | `workflow_admin` + `script_admin`, 또는 admin |
| 게시·중지·재시도, 실행 사용자 지정, 실제 실행 시험 | admin |
| 진행 표시줄·기록 보기 | 대상 레코드 읽기 권한. 스텝의 입력·출력은 보이지 않는다 |
- 실행 사용자로 admin Role을 가진 사용자는 지정할 수 없다

## 14. API
- `/api/v1/workflow`: 초안 저장, 검사, 게시, 중지, 버전 비교, 모의 실행, 시작
- `/api/v1/workflow/run`: 목록, 상세, 재시도, 건너뛰기, 취소 / `/workflow/record/{table}/{sys_id}`: 폼용 진행 상태와 버튼
- `/api/v1/workflow/task`: 내 목록, 가져가기, 완료, 담당자 변경. 결재 API는 P-23
- 액션은 `/api/v1/workflow/action`. 요청·응답 형식은 §14.10

### 14.1 M8.4a 상세 (2026-12-10 승인)
**테이블** (`V202612201000__workflow.sql`)
| 테이블 | 컬럼 | 쓰기 |
|---|---|---|
| `sys_workflow` | name(고유), table_name, description, active, current_version, run_as, order | workflow_admin. `active`·`run_as`는 admin, `current_version`은 엔진만(읽기 전용) |
| `sys_workflow_version` | workflow, version, definition, notes, published_by, published_on | 엔진만 (Table API 403). 게시한 버전은 바뀌지 않는다 |
| `sys_workflow_draft` | workflow, definition, sys_mod_count | 워크플로우 API만. 캡처·감사 안 함 |
| `sys_workflow_run` | workflow, version, table_name, document, status, stage, position, started_by, run_as, trigger_type, depth, parent_run, context, error, started_on, ended_on | 엔진만 |
| `sys_workflow_step_run` | run, step_id, step_type, status, inputs, outputs, error, started_on, ended_on | 엔진만 |
- 실행 목록·상세는 Table API로 읽는다 (workflow_admin). 재시도·취소 API는 M8.4e

**정의 (M8.4a에서 쓰는 부분)**
```json
{
  "trigger": { "type": "record_updated", "table": "x_test", "condition": "priority=1",
               "include_children": true, "frequency": "on_change", "change_fields": ["priority"],
               "if_running": "skip", "source": "all", "roles": [] },
  "variables": [{ "name": "reason", "type": "string", "mandatory": false }],
  "stages": [{ "id": "main", "label": "Main", "steps": [
    { "id": "find", "type": "action", "action": "lookup_record",
      "inputs": { "table": "sys_user", "query": "user_name={{record.caller}}" } },
    { "id": "check", "type": "if",
      "branches": [{ "match": "all", "conditions": [{ "value": "{{steps.find.found}}", "operator": "=", "compare": "true" }],
                     "steps": [{ "id": "set", "type": "action", "action": "update_record",
                                 "inputs": { "values": { "assigned_to": "{{steps.find.sys_id}}" } } }] }],
      "else": [{ "id": "stop", "type": "end", "state": "cancelled" }] }
  ] }]
}
```
- 트리거 `type`: `record_created`, `record_updated`, `record_created_or_updated`, `manual`, `api`, `subflow`(M8.4d-2b, 다른 워크플로우의 subflow 스텝으로만 시작, `outputs`: 돌려줄 변수 이름), `scheduled`(M8.4d-3a, `schedule`), `event`(M8.4d-3a, `event`). `frequency`(수정할 때): `on_match`(기본), `on_change`, `first_only`, `every`. `if_running`: `skip`(기본), `restart`, `parallel`. `source`: `all`(기본), `ui`, `api`(OAuth 연계)
- `manual`·`api`는 `roles`에 있는 Role만 시작한다. 비우면 admin만
- 스텝 `type`: `action`, `if`, `end`(`completed`·`cancelled`). 단계는 순서대로 담는 그릇이며 `enter_values`·`go_to_stage`는 M8.4c
- 레코드 액션
  | action | 입력 | 출력 |
  |---|---|---|
  | `lookup_record` | table, query | found, sys_id, values |
  | `lookup_records` | table, query, limit(최대 500) | count, sys_ids |
  | `create_record` | table, values | sys_id |
  | `update_record` | table·sys_id(생략하면 대상 레코드), values | sys_id |
  | `delete_record` | table·sys_id(생략하면 대상 레코드) | sys_id |
  - `run_as_system: true`면 system 권한으로 실행한다 (ADR-011 결정 4)
- `if`: 가지마다 `conditions`(값 비교, `match` all·any) 또는 `record_condition`(대상 레코드의 Encoded Query). 맞는 첫 가지를 실행하고 없으면 `else`. 연산자 `=`, `!=`, `>`, `>=`, `<`, `<=`, `empty`, `not_empty`, `contains`
- 값 치환은 §3.2. 문자열 전체가 `{{…}}` 하나면 값의 타입을 유지한다

**실행**
- 트리거는 쓰기 리스너에서 평가하고 run과 첫 작업을 저장 트랜잭션에 넣는다. 스텝 하나가 작업 하나이며, 스텝 실행·스텝 기록·다음 작업 등록이 한 트랜잭션이다
- 실행 사용자는 `run_as`, 없으면 시작한 사람. system이 시작하면(다른 엔진의 저장 등) `run_as`가 있어야 하고 없으면 오류로 남긴다
- 스텝이 실패하면 그 스텝의 변경은 되돌리고 실행을 `error`로 멈춘다. 레코드를 지우면 그 레코드의 진행 중인 실행을 취소한다

**API** (`/api/v1/workflow`)
| 메서드 | 경로 | 요청 → 응답 | 권한 |
|---|---|---|---|
| GET | `/{id}/draft` | → `{definition, mod_count}` (초안이 없으면 현재 버전) | workflow_admin |
| PUT | `/{id}/draft` | `{definition, mod_count}` → 같은 형식. mod_count가 다르면 409 | workflow_admin |
| POST | `/{id}/validate` | `{definition?}`(없으면 초안) → `{errors:[{path, code, message}]}` | workflow_admin |
| POST | `/{id}/publish` | `{notes, from_version?}` → `{version}`. 검사 실패면 400 + errors | admin |
| GET | `/{id}/versions`, `/{id}/versions/{n}` | → 버전 목록 / `{version, definition, notes, …}` | workflow_admin |
| POST | `/{id}/start` | `{table?, sys_id?, inputs?}` → 201 `{run}` | 트리거 `roles` |
| GET | `/record/{table}/{sys_id}` | → `{runs:[…], manual:[{sys_id, name}]}` | 레코드 읽기 |
- 스크립트: `gs.startWorkflow(name, record, inputs)` → 실행 sys_id. API 시작과 같은 검사

### 14.2 M8.4b 상세 (2026-12-10 승인)
**화면**
| 화면 | 경로 | 내용 |
|---|---|---|
| 워크플로우 목록 | `/app/workflows` (메뉴 Workflows) | 이름, 테이블, 트리거, 상태(초안·게시·사용 중지), 버전, 진행 중·오류 건수(실행 목록으로 연결), 새로 만들기(이름·테이블), 복사, 사용·사용 중지(admin), 설정(범용 폼: 설명·실행 사용자) |
| 설계 | `/app/workflow-designer/{sys_id}` | 위: 초안 저장·검사·모의 실행·게시(admin). 왼쪽: 트리거 카드와 단계별 스텝 카드(`@dnd-kit` 끌어 놓기, 손잡이에서 Space·화살표, ↑↓ 버튼). if 가지·else 안에도 스텝을 넣는다. 오른쪽: 고른 카드의 설정과 값 선택기. 아래: 자동으로 그리는 읽기 전용 흐름 그림 |
- 검사 문제는 경로(`stages[0].steps[1].inputs.table`)로 카드를 찾아 표시하고, 카드를 고르면 설정 패널에 문제를 보여 준다
- 게시 대화상자는 지금 버전과의 차이(정의를 경로별로 편 표)와 변경 내용을 받는다. 초안이 바뀌었으면 먼저 저장한다. 이전 버전을 고르면 그 버전을 새 번호로 게시한다(되돌리기)
- 실행 목록·상세 전용 화면은 재시도·취소와 함께 M8.4e. 그 전에는 범용 목록·폼

**API** (`/api/v1/workflow`, 권한 workflow_admin)
| 메서드 | 경로 | 요청 → 응답 |
|---|---|---|
| GET | `` (목록) | → `{workflows:[{sys_id, name, table_name, description, trigger, status, version, has_draft, running, errors}]}` (읽을 수 있는 워크플로우) |
| POST | `/{id}/copy` | `{name}` → 201 `{sys_id}`. 원본의 초안(없으면 현재 버전)을 새 워크플로우의 초안으로. 실행 사용자는 복사하지 않는다 |
| POST | `/{id}/values` | `{definition, step}` → `{values:[{path, type, label?, reference?}]}`. 그 스텝 앞에서 쓸 수 있는 값(§3.2). 뒤 스텝의 값·비밀 필드는 없다. step이 없으면 정의 끝 |
| POST | `/{id}/simulate` | `{definition?, sys_id?, values?, inputs?}` → `{started, status, error, timed_out, run_as, system_steps, steps, changes, effects}` |

**모의 실행** (§10)
- 정의(없으면 초안)를 검사한 뒤(실패면 400 `WORKFLOW_INVALID`) 한 트랜잭션에서 실제 엔진으로 끝까지 진행하고 항상 롤백한다. 실행 기록이 참조하는 임시 버전(겹치지 않는 음수 번호, 동시 모의 실행이 서로 기다리지 않게)도 롤백된다
- 시작 레코드: `sys_id`가 있으면 그 레코드(시험하는 사람이 읽을 수 있어야 한다. `values`가 있으면 먼저 그 값으로 수정한다), 없으면 `values`로 새 레코드를 만든다(생성 트리거만). 트리거 조건에 맞지 않으면 `started=false`
- **모든 스텝을 시험하는 사람의 권한으로 실행한다.** `run_as`·`run_as_system`은 무시하고 결과에 `run_as`(실제 실행 사용자), `system_steps`로 알린다. 실행 사용자 권한으로 돌리면 시험하는 사람이 볼 수 없는 데이터가 결과에 나오기 때문이다
- 대상 레코드(`record`·`trigger.record`·`trigger.previous`)도 시험하는 사람의 권한으로 읽는다. 필드 ACL로 가려진 값은 비어 있다
- 결과의 레코드 변경(`changes`)은 시험하는 사람이 읽을 수 있는 레코드의 바뀐 필드만 (값은 끝난 시점, 비밀 필드·`sys_` 필드 제외). 지운 레코드는 지우기 전 값으로 읽기 권한을 보고, 만들었다가 지운 레코드는 보여 주지 않는다
- 보내지 않는 것(`effects`, `DryRun`): Outbound REST는 보내지 않고 `200`·빈 본문을 돌려준다(주소만 기록, 쿼리·헤더·본문 제외). OAuth 자격증명의 토큰도 받지 않는다(client secret을 보내지 않는다). 메일(제목·주소), 작업 등록(종류·이름)도 기록만 한다. 다른 워크플로우는 시작하지 않는다. 엔진 오류의 syslog도 남기지 않는다(스크립트 오류의 syslog는 남는다)
- 값 선택기와 검사에서 if의 가지끼리는 서로의 출력을 쓸 수 없다. if 뒤에서는 모든 가지의 출력을 쓸 수 있다(지나가지 않은 가지의 값은 비어 있다)
- 30초(`statement_timeout` 포함)·스텝 2,000개 상한. 응답을 직접 정하는 기능은 저장한 시험과 함께 M8.4e

### 14.3 M8.4c-1 상세 (2026-12-10 승인)
M8.4c는 둘로 나눈다. **c-1**: 엔진(대기·재개)·단계·작업·결재 연결·담당자 지정·보호 필드·작업 API·설계 화면. **c-2**: 업무 폼 진행 표시줄·작업 버튼·내 작업 화면·목록의 현재 단계 컬럼. 하위 작업, 작업 기한, 스크립트 담당자 지정은 M8.4d.

**정의 추가**
```json
{
  "protected_fields": ["state"],
  "stages": [{ "id": "triage", "label": "Triage", "enter_values": { "state": "2" }, "steps": [
    { "id": "accept", "type": "user_task", "label": "Accept the incident",
      "assignee": { "type": "rule", "pick": "group", "fallback_group": "Service Desk" },
      "complete_when": "state=6",
      "outcomes": [
        { "id": "accept", "label": "Accept", "assign_to_me": true, "values": { "state": "3" } },
        { "id": "return", "label": "Return", "comment_required": true, "go_to_stage": "triage",
          "mandatory_fields": ["close_notes"] },
        { "id": "forward", "label": "Forward", "choose_next": { "groups": ["Network", "Server"] } } ] },
    { "id": "ok", "type": "approval", "template": "Risk acceptance",
      "chosen": { "1": { "type": "field", "value": "requested_by.manager" } },
      "on_approved": { "values": { "state": "6" } },
      "on_rejected": { "go_to_stage": "triage" },
      "on_withdrawn": { "go_to_stage": "triage" } },
    { "id": "back", "type": "go_to_stage", "stage": "triage" } ] }]
}
```
- `protected_fields`: 대상 테이블의 필드. 이 워크플로우의 실행이 진행 중(`running`·`waiting`)인 레코드에서 워크플로우가 아닌 저장(화면·REST·스크립트·BR)으로 바꾸면 409 `WORKFLOW_PROTECTED`. 레코드를 지우면 진행 중인 실행을 취소한다
- 단계 `enter_values`: 단계에 들어갈 때(되돌아올 때도) 대상 레코드에 저장한다. 값에 `{{…}}`를 쓸 수 있다. 단계에 들어간 기록은 스텝 기록(`step_type=stage`)으로 남긴다 (진행 표시줄용)
- `go_to_stage`(스텝·작업 결과·결재 결과): **앞 단계(지금 단계 포함)로만**. 실행당 10회를 넘으면 실행 오류. 앞으로 건너뛰기는 `if`로 한다
- 워크플로우가 하는 저장(단계 값, 결과 값, 결재 결과 값, `assign_to_me`)은 실행 사용자의 이름으로 system 권한으로 한다. 작업에서 사람이 입력한 필드(`fields`)는 그 사람의 권한으로 저장한다(ACL·BR 검증 적용). 둘 중 하나라도 실패하면 작업은 완료되지 않는다

**작업 `user_task`** (`sys_workflow_task`)
- 만들면 실행은 `waiting`. 완료하면 같은 트랜잭션에서 결과를 저장하고 다음 스텝 작업을 등록한다
- 결과: `id`·`label`(필수), `mandatory_fields`(완료 요청의 `fields`나 레코드에 값이 있어야 한다), `comment_required`, `values`, `go_to_stage`, `assign_to_me`(대상 레코드의 `assigned_to`를 완료한 사람으로), `choose_next`(다음 담당자를 고른다. `groups`로 고를 수 있는 그룹 제한)
- `complete_when`: 대상 레코드를 저장했을 때 이 조건에 맞으면 결과 `condition`으로 완료한다(실행 사용자 이름)
- 출력: `outcome`, `completed_by`, `comments`, `assigned_to`, `assignment_group`
- 처리할 수 있는 사람: 담당자, (담당자가 없으면) 그룹 구성원, admin. 가져가기(claim)는 그룹 구성원이 담당자 없는 작업에. 두 명이 동시에 가져가면 한 명만 성공(409). 담당자 변경은 현재 담당자·그룹 관리자·admin

**결재 `approval`**
- `template`은 결재 양식 이름(이관용). `chosen`은 양식에서 "요청할 때 선택"으로 둔 차수별 결재자(담당자 지정 방식, 사용자로 풀리는 것만)
- 요청자는 시작한 사람, 없으면 실행 사용자. 결과(`approved`·`rejected`·`withdrawn`)의 값 저장·이동은 결정과 같은 트랜잭션. 실패하면 결정도 저장되지 않는다. 워크플로우 밖에서 결재가 취소되면(문서 삭제 등) 실행도 취소
- 출력: `result`, `request`, `last_approver`, `comments`

**담당자 지정** (`assignee`)
| `type` | `value` |
|---|---|
| `user` / `group` | 사용자 `user_name` / 그룹 이름 (이관용) |
| `field` | 대상 레코드의 reference 필드 경로 (`assignment_group`, `requested_by.manager`, 한 단계까지) |
| `role` | Role 이름. 그 Role을 가진 활성 사용자 중 진행 중 작업이 가장 적은 사람 |
| `rule` | `sys_assignment_rule`을 `order` 순서로 검사해 처음 맞는 규칙의 그룹 |
| `manual` | 앞 작업 결과의 `choose_next`로 고른 사용자·그룹 |
- `pick`: `group`(그룹에만, 기본) / `least_busy`(그룹 구성원 중 진행 중 작업이 가장 적은 사람, 같으면 `user_name` 순)
- 못 찾으면 `fallback_group`(작업은 필수, 게시 전 검사에서 그룹이 있는지 본다). 예비 그룹도 없으면 실행 오류
- 대상 환경에 사용자·그룹이 없을 때 Update Set Preview 경고는 M8.4e(저장한 시험과 함께)로 미룬다

**API** (`/api/v1/workflow/task`, 로그인 사용자)
| 메서드 | 경로 | 요청 → 응답 |
|---|---|---|
| GET | `?filter=mine\|group\|done` | → `{tasks:[{sys_id, label, state, workflow, table_name, document, display, assigned_to, assignment_group, outcomes, created}], counts:{mine, group}}` |
| POST | `/{id}/claim` | → 200. 담당자가 이미 있으면 409 `WORKFLOW_TASK_TAKEN` |
| POST | `/{id}/assign` | `{user?, group?}` → 200 |
| POST | `/{id}/complete` | `{outcome, comments?, fields?, next:{user?, group?}}` → 200. 검증 실패는 400(필드 오류) |
- `GET /api/v1/workflow/record/{table}/{id}`에 `tasks`(이 레코드의 열린 작업과 내가 할 수 있는지)를 더한다. 진행 표시줄용 단계 기록은 c-2
- 작업 테이블은 Table API로 workflow_admin만 읽고, 쓰기는 작업 API로만

**모의 실행**: 요청에 `outcomes: {스텝 id: 결과 id}`, `approvals: {스텝 id: approved|rejected|withdrawn}`. 없으면 첫 결과·승인. 작업 레코드·결재 문서는 만들지 않고 시험하는 사람이 처리한 것으로 이어서 진행한다

### 14.4 M8.4c-2 상세 (2026-12-14 승인)
- **폼 영역 표시**: 폼 번들 `tabs.workflow` — 이 테이블에 게시된 워크플로우가 있거나 레코드에 실행이 있으면 true. true일 때만 폼이 상태 API를 부른다
- **진행 표시줄**: `GET /api/v1/workflow/record/{table}/{id}`에 `progress` — 진행 중인 실행(없으면 가장 최근 실행) 중 단계가 있는 것. 단계마다 `done`(마지막으로 끝낸 작업의 처리자·시각, 작업이 없으면 다음 단계에 들어간 시각)·`current`(열린 작업의 담당자 또는 그룹, 들어온 시각)·`pending`. 실행 상태(취소·오류)는 함께 보이고, 결재를 기다리면 결재 문서 링크. 실행의 정의 버전으로 단계를 그린다. 스텝 입력·출력은 내보내지 않는다
- **작업 버튼**: 열린 작업마다 가져가기(`can_claim`), 결과 버튼(`can_complete`). 결과를 누르면 대화 상자에서 의견·다음 담당자를 받고, 결과의 필수 필드는 폼에서 바꾼 값을 함께 보낸다. 저장하지 않은 변경이 있으면 확인을 받는다(끝나면 폼을 다시 읽는다). 수동 트리거는 "시작: 이름" 버튼
- **진행 기록 탭**: `GET …/record/{table}/{id}/history` → 실행마다 단계 진입·끝낸 작업(결과·처리자·시각)·취소된 작업. 레코드 읽기 권한이 없으면 404
- **내 작업**: `/app/tasks` (홈 메뉴 "My Tasks"), 나에게 할당 / 내 그룹 / 내가 처리, 대기 건수, 가져가기, 레코드 링크. 결과 처리는 업무 폼에서 한다(결과마다 필수 필드가 다르다)
- **목록의 현재 단계**: 가상 컬럼 `$workflow_stage`. 단계가 있는 게시 워크플로우가 있는 테이블이면 컬럼 설정에서 고를 수 있고 `sys_ui_list`·개인 설정에 저장된다. 정렬·필터는 없다. 값은 `POST /api/v1/workflow/stages {table, ids}` → `{stages: {sys_id: 단계 이름}}`(최대 200건, 사용자가 읽을 수 있는 레코드만). Table API `view` 컬럼에는 들어가지 않는다
- 단계·작업·결과 이름은 `sys_ui_message`로 번역한다(영어 원문이 키, P-19 §12.2)

### 14.5 M8.4d-1 상세 (2026-12-14 승인)
M8.4d는 넷으로 나눈다. **d-1**: 기본 액션과 오류 처리. **d-2**: 나머지 흐름 제어(switch, for_each 500, until 100, parallel 10, wait, 하위 워크플로우 깊이 5). **d-3**: 예약·이벤트 트리거, 작업 기한, 하위 작업. **d-4**: 사용자 정의 액션.
- **새 액션** (`action` 스텝의 `action`):
  - `script` — `inputs.script`(함수 본문), `inputs.inputs`(이름 → 값, `{{…}}` 가능), `inputs.outputs`(남길 출력 이름), `inputs.timeout`(초, 기본 10·최대 60). 스크립트 글에는 `{{`를 쓸 수 없다(값은 입력으로 넘긴다). 실행 사용자 권한(`run_as_system`을 켜도 system으로 실행하지 않는다), `RestMessage`는 `NOT_ALLOWED` 오류를 돌려준다. Script Include는 스크립트 안에서 `include()`로 부른다(별도 액션 없음). 스크립트 스텝을 추가·변경하는 초안 저장은 `script_admin`·`admin`만(403 `WORKFLOW_SCRIPT_ROLE`), 게시 전 검사에서 구문 오류는 `SCRIPT_SYNTAX`
  - `rest` — `api`(`scope.메시지`), `function`, `params`·`query`·`headers`(이름 → 값), `body`, `extract`(이름 → JSON pointer), `retry_safe`. 출력 `status`, `body`, `values.{이름}`. 상태 400 이상·연결 오류는 실패
  - `send_notification` — `notification`(호출형 알림 이름), `users`·`groups`(이름·sys_id·`{{…}}`), `variables`. 출력 `sent`, `emails`
  - `fire_event` — `event`(등록된 이벤트), `parm1`, `parm2`. 출력 `fired`
  - `set_variable` — `values`(선언한 변수 → 값). 실행 기록의 변수만 바꾸고 같은 작업 안에서 다음 스텝으로 간다
  - `log` — `level`(info·warn·error), `message`. syslog 출처 `workflow:{워크플로우}/{스텝}`
  - `assign` — `assignee`(작업과 같은 방식, `manual` 제외), `user_field`·`group_field`(기본 `assigned_to`·`assignment_group`). 출력 `assigned_to`, `assignment_group`
- **담당자 지정 `value`**: 앞 스텝 출력의 sys_id(`{{…}}`)가 활성 사용자면 사용자, 활성 그룹이면 그룹. 아니면 예비 그룹(필수)
- **REST 실행**: 엔진은 입력을 치환해 실행 기록에 `waiting {step, external: rest, inputs, key}`로 저장하고 상태 `waiting`, 호출 작업을 등록한다. 호출 작업(`workflow.rest`, 다시 보내도 안전하면 `workflow.rest.safe`)은 트랜잭션 밖에서 실행 사용자로 호출하고, 새 트랜잭션에서 실행을 잠근 뒤 아직 그 스텝을 기다리면 결과를 저장하고 다음 스텝 작업을 등록한다. `Idempotency-Key`는 `{실행}:{스텝}:{순번}`(재시도는 같은 값). GET·HEAD·PUT·DELETE는 다시 보내도 안전하다. 호출 중 서버가 꺼지면 안전하지 않은 호출은 작업 큐가 `needs_check`로 남기고 정리 작업이 실행을 `needs_check`로 바꾼다. 모의 실행은 같은 트랜잭션에서 DryRun 응답(200·빈 본문)을 쓴다
- **오류 처리** (`on_error`): `{action: stop}`(기본) / `{action: continue}`(출력 `error`, 다음 스텝) / `{action: retry, attempts: 2~5(기본 3), interval: 10~3600초(기본 60)}`. 재시도는 스텝 기록에 `retrying`을 남기고 그 시각에 같은 스텝을 다시 실행한다. POST·PATCH REST는 `retry_safe` 없이는 재시도 불가(`RETRY_UNSAFE`). 재시도를 다 쓰면 stop과 같다
- **`try` 스텝**: `{id, type: try, steps, catch}`. 안에서 처리하지 못한 오류(스텝 실패, if 조건 오류)는 가장 안쪽 try가 받아 출력 `steps.{try id}.error`·`failed_step`을 남기고 catch를 실행한다. 실행 제한(스텝 수 등) 오류는 받지 않는다. try 안에서는 다른 단계로 갈 수 없다(`TRY_STAGE`)
- **처리하지 못한 오류**: 실행 `error` + `workflow_admin` 사용자에게 호출형 알림 `workflow.run.error`(baseline, 변수 workflow·step·error). 모의 실행은 알리지 않는다
- **설계 화면**: 새 액션 설정(스크립트는 Monaco, 자동완성 `workflow` 정의), 오류 처리, try 카드(본문·catch 목록). 알림·이벤트는 이름 목록에서 고른다

### 14.6 M8.4d-2a 상세 (2026-12-14 승인)
d-2는 둘로 나눈다. **d-2a**: switch, for_each, until, wait (실행 하나 안). **d-2b**: parallel, subflow (자식 실행, `parent_run`).
- **switch**: `{type: switch, value, cases: [{equals, steps}], default}`. 값이 같은 첫 case(같음 비교는 if의 `=`와 같이 숫자면 숫자로), 없으면 default. if와 같은 명령으로 펼치고 출력도 `branch`(case 순서 또는 `else`)
- **for_each**: `{type: for_each, items: "{{…}}", steps}`. 목록은 배열(조회의 `sys_ids` 등), 쉼표로 구분한 글자, 값 하나. 500건을 넘으면 스텝 오류(자르지 않음, try가 받을 수 있음). 회차마다 출력 `item`·`index`·`count`, 본문 출력은 회차마다 덮어쓴다. 조회의 `sys_ids`면 값 선택기에서 `item`은 그 테이블의 참조
- **until**: `{type: until, match, conditions | record_condition, steps}`. 본문을 실행한 뒤 조건을 본다. 조건에서 `steps.{id}.count`는 이번 회차까지의 수. 100회 안에 맞지 않으면 스텝 오류
- **반복 상태**는 실행 기록의 `context.loops`(스텝 id → 목록·위치 또는 회차). 반복 안에서는 단계를 옮길 수 없다(`LOOP_STAGE`, 작업 결과·결재 결과 포함). try가 오류를 받으면 try 안에서 시작한 반복을 지운다
- **wait**: `{type: wait, mode, …}`, 출력 `timed_out`
  - `duration` + `seconds`(1초~30일) + `calendar?`(업무 시간표 이름, 비우면 24시간 기준. M8.5c-2): 깨우기 작업(`workflow.wake`)을 그 시각에 등록
  - `field` + 날짜·날짜시간 필드: 그 시각에 깨운다. 비었거나 지났으면 바로 진행
  - `condition` + `condition`(Encoded Query) + `timeout`: 지금 맞으면 바로 진행. 아니면 그 레코드가 저장될 때마다(작업의 `complete_when`과 같은 곳, system 권한) 조건을 보고, `timeout`이 지나면 `timed_out=true`
  - `event` + `event`(등록된 이벤트) + `timeout`: 같은 레코드의 그 이벤트를 나눌 때(`EventReceiver`) 깨운다
  - 깨우기 작업은 기다리기 시작한 회차(`waiting.key`)가 같을 때만 진행한다(반복 안의 wait가 앞 회차 작업으로 깨지 않게)
- **모의 실행**: 시간·날짜 wait는 바로 지나가고, 조건·이벤트 wait는 요청의 `waits` {스텝 id: `met`(기본) | `timed_out`}
- **설계 화면**: switch(case 추가·삭제), 반복 카드(본문 목록), until 조건(if와 같은 편집기), wait 설정, 모의 실행의 wait 결과 선택

### 14.7 M8.4d-2b 상세 (2026-12-14, 기본안)
parallel과 subflow는 **자식 실행**(`sys_workflow_run.parent_run`, `depth` = 부모 + 1, 최대 5)으로 돈다. 자식은 부모의 실행 사용자·시작한 사람·대상 레코드를 그대로 쓰고, 부모의 트랜잭션에서 만든다(만들지 못하면 스텝 오류, try가 받을 수 있음).
- **parallel**: `{type: parallel, mode: all | any, branches: [{steps}]}` (2~10갈래), 출력 `first`(먼저 끝난 갈래 순서, 0부터)·`completed`(끝난 갈래 수)
  - 갈래마다 자식 실행 하나. 부모 context를 복사해 시작하고(부모의 try·반복·기다림은 빼고), 갈래 끝(`BranchEnd`)에 오면 완료
  - 부모는 `waiting {join: parallel, children: {자식 id: 갈래 순서}}`로 기다린다. 자식이 끝나면 같은 트랜잭션에서 부모를 잠그고 합친다: 그 갈래 안 스텝의 출력과 갈래가 `set_variable`로 바꾼 변수만. 갈래끼리는 서로의 값을 쓸 수 없다(게시 전 검사)
  - `all`: 모두 끝나면, `any`: 하나 끝나면 나머지를 취소하고 이어 간다
  - 갈래가 실패·취소되면 나머지를 취소하고 parallel 스텝의 오류(try가 받거나 실행 실패). 자식의 오류는 관리자 알림을 보내지 않는다(부모가 처리하거나 알린다)
  - 갈래 안에서는 단계를 옮기거나(`BRANCH_STAGE`, 작업·결재 결과 포함) 워크플로우를 끝낼 수 없다(`BRANCH_END`): 단계와 종료는 부모 실행 하나가 정한다
- **subflow**: `{type: subflow, workflow: 이름, inputs: {변수: 값}}`. 트리거가 `subflow`인 게시 워크플로우를 자식 실행으로 시작하고, 끝나면 그 트리거의 `outputs` 변수를 스텝 출력으로 받는다
  - 게시 전 검사: 게시한 subflow인지(`UNKNOWN_SUBFLOW`), 필수 입력, 없는 입력, 대상 테이블이 있으면 부르는 워크플로우의 트리거 테이블과 같은지(`SUBFLOW_TABLE`). 값 선택기에서 출력을 고를 수 있다
  - 하위 워크플로우는 실행할 때의 게시 버전을 쓴다. 실패·취소는 parallel과 같이 스텝 오류
  - subflow 트리거는 레코드 저장·수동·API로 시작하지 않는다
- **취소**: 실행을 취소하면(되돌아가기 `restart`, 레코드 삭제 등) 진행 중인 자식 실행도 취소한다. 자식이 취소되면 부모에 알린다
- **보이는 곳**: 진행 표시줄·진행 기록·목록의 현재 단계는 부모 실행만 본다(`parent_runISEMPTY`). 자식의 작업은 내 작업에 그대로 보인다
- **모의 실행**: 자식 실행도 같은 트랜잭션에서 차례로 끝까지 진행하고(갈래는 초안 프로그램, subflow는 게시 버전) 모두 롤백한다
- **설계 화면**: parallel 카드(갈래별 목록, 갈래 추가·삭제, 이어 갈 조건), subflow 설정(워크플로우 이름, 입력), 트리거 `subflow`와 출력 변수

### 14.8 M8.4d-3a 상세 (2026-12-14 승인)
d-3은 둘로 나눈다. **d-3a**: 예약·이벤트 트리거 (마이그레이션 없음). **d-3b**: 작업 기한, 하위 작업 (마이그레이션).
- **예약 트리거**: `{type: scheduled, schedule: {type: daily | weekly | monthly | interval | once, run_time, days_of_week, day_of_month, interval_minutes, run_at, time_zone}, table?, condition?}`
  - 일정 값과 계산은 P-12 예약 작업(§A.5)과 같다(`Schedule`). 시간대가 비면 테넌트 시간대. 게시 전 검사도 같은 규칙(`trigger.schedule.{필드}`)
  - 작업 큐는 `ScheduleSource`(job 패키지의 인터페이스)로 게시한 예약 워크플로우의 일정을 읽어 다음 회차 하나만 둔다(group key `schedule:workflow:{워크플로우}`). 게시·중지·이관이 커밋되면 큐를 다시 맞춘다
  - 회차 작업 `workflow.scheduled`(EXTERNAL, 레코드마다 시작을 따로 커밋): 테이블이 없으면 실행 하나, 있으면 조건에 맞는 레코드마다 하나. 1,000건을 넘으면 시작하지 않고 syslog 오류. 진행 중인 실행은 `if_running`을 따른다
  - 실행 사용자 필수: 게시할 때 `run_as`가 없으면 `RUN_AS_REQUIRED`, 실행할 때 없으면 시작하지 않고 오류. 시작한 사람은 없다(`started_by` 비움)
- **이벤트 트리거**: `{type: event, event: 등록된 이벤트 이름, table?, condition?}`
  - 이벤트를 나눌 때(`EventReceiver`, 같은 트랜잭션) 시작한다. 테이블이 있으면 이벤트의 레코드가 그 테이블이고 조건에 맞을 때만(레코드 없는 이벤트는 건너뜀)
  - `{{trigger.event.name}}`·`parm1`·`parm2`를 쓸 수 있다 (이벤트 트리거에서만, 값 선택기에도 나온다)
  - 시작한 사람은 이벤트를 발생시킨 사용자, 실행 사용자는 워크플로우의 `run_as`가 우선. 둘 다 없으면 시작하지 않고 오류. 워크플로우 하나의 오류는 savepoint로 되돌리고 다른 워크플로우·이벤트 처리를 막지 않는다
- **SLA 트리거** (M8.5c-1, P-16 §7): `{type: sla, sla: SLA 정의 이름, at: 기준점(%), table, condition?}`. 대상 레코드로 실행하고 `{{trigger.sla.name}}`·`due`·`percent`·`breached`를 쓸 수 있다. 실행 사용자는 필수
- 예약·이벤트·SLA·subflow 트리거에는 저장 경로(`source`)·Role 제한을 쓰지 않는다(설계 화면에서 숨김)
- **모의 실행**: 예약은 테이블이 있으면 레코드 하나(`sys_id`)로, 없으면 레코드 없이. 이벤트는 요청의 `event` {parm1, parm2}
- **설계 화면**: 트리거 설정에 일정 입력(반복·요일·날짜·시각·간격·한 번·시간대), 이벤트 이름 선택. 모의 실행에 parm 입력

### 14.9 M8.4d-3b 상세 (2026-12-14, 기본안)
- **작업 기한**: `user_task.due` = `{after_hours (1~8760) + calendar?(업무 시간표 이름, M8.5c-2) | field (date·date_time 필드), action: notify | reassign | go_to_stage, notification?, assignee?, stage?}`
  - 둘 중 하나만. 날짜 필드가 비었으면 기한 없음. 작업을 만들 때 `sys_workflow_task.due_on`에 넣고 그 시각에 `workflow.task_due` 작업을 등록한다(실행과 같은 group key)
  - 그 시각에 작업이 열려 있고 기한이 그대로면 `overdue=true` 후: `notify`는 called 알림을 담당자(없으면 그룹)에게(변수 `task`, `due_on`), `reassign`은 `assignee`를 할당 규칙으로 다시 지정(작업을 만들 때 값을 풀어 둔다), `go_to_stage`는 결과 `overdue`로 작업을 끝내고 그 단계로 이동. 한 번만 처리한다
  - 결과 id `overdue`는 예약어(`condition`과 같이). 모의 실행에는 기한을 두지 않는다
  - 내 작업 목록·레코드의 작업 줄에 기한과 "기한 지남" 표시
- **하위 작업 스텝** `sub_tasks`: `{table, records: [{values}] (1~50), parent_field? (대상 테이블 참조 필드), complete_when (대상 테이블의 조건), mode: all | any}`
  - 실행 사용자 권한으로 만든다(ACL 적용). `parent_field`에는 실행의 레코드
  - 만든 레코드가 저장·삭제될 때마다 조건을 다시 본다(system 권한, 조건 wait와 같은 방식). 지운 레코드는 기다리지 않는다. 출력 `sys_ids`(목록), `completed`(조건에 맞는 수)
  - 실행을 취소해도 만든 레코드는 지우지 않는다. 모의 실행은 모두 완료로 보고 이어 간다(만든 레코드는 롤백)
- **설계 화면**: 작업 설정에 기한(시간·날짜 필드, 처리, 알림·새 담당자·단계), 하위 작업 스텝 설정(테이블, 부모 참조 필드, 레코드 값, 완료 조건, 모두·하나)

### 14.10 M8.4d-4a 상세 (2026-12-14 승인)
d-4는 둘로 나눈다. **d-4a**: 서버(저장·게시·실행·시험·API). **d-4b**: 액션 목록·편집 화면, 설계 화면의 액션 스텝·입력·값 선택기.
- **저장**: `sys_workflow_action`(name·label·description·active·current_version, 캡처), `sys_workflow_action_version`(게시본, 바뀌지 않음, 캡처), `sys_workflow_action_draft`(초안, 이관 안 함). 버전·초안은 액션 API만 쓴다. 액션 레코드는 Table API로 만들고 지운다
- **정의**: `{inputs: [{name, label, type, mandatory, default, choices}], steps, outputs: [{name, label, type, value}]}`
  - 스텝은 기본 액션과 if·switch·try·for_each·until만. 사람 작업·결재·단계 이동·종료·wait·parallel·subflow·sub_tasks·다른 액션은 `ACTION_STEP`
  - 값은 `{{inputs.x}}`와 앞 스텝 출력, `{{run.*}}`만. 대상 레코드(`record`·`trigger`)와 `variables`는 쓸 수 없다(필요한 값은 입력으로). 출력 `value`는 정의 끝에서 쓸 수 있는 값
  - 입력의 `default`는 값 하나, `choices`가 있으면 기본값은 그 안에서
- **부르기**: 스텝 `{type: custom_action, action: 이름, inputs: {입력: 값}}`. 출력은 `{{steps.{id}.{출력}}}`
  - 게시 전 검사: 게시·활성 액션인지(`UNKNOWN_ACTION`), 필수 입력(기본값 있으면 생략 가능), 없는 입력, 출력 이름
  - 워크플로우를 게시할 때 스텝에 그때 게시한 액션 버전 번호(`version`)를 넣고, 버전 행의 `actions`에 부르는 액션 이름을 둔다. 새 액션 버전은 워크플로우를 다시 게시해야 쓴다. 비활성 액션은 새로 게시할 때만 막고 이미 고정한 버전은 그대로 돈다
- **실행**: subflow와 같은 자식 실행(`action_version`, 부모의 워크플로우·버전·실행 사용자·시작한 사람, 대상 레코드 없음, 깊이 +1). 입력은 기본값 → 넘긴 값 순으로 채워 변수로 둔다. 끝(`ActionEnd`)에서 출력을 계산해 부모의 스텝 출력으로 넘긴다. 실패·취소는 스텝 오류(try가 받을 수 있음)
- **사용처·삭제**: 게시한 워크플로우가 부르는 액션은 지우거나 이름을 바꿀 수 없다(409 `WORKFLOW_ACTION_IN_USE`, 부르는 워크플로우 이름). 진행 중인 실행이 쓰는 액션도 지울 수 없다. 지우면 초안·버전도 지운다
- **시험**: 액션만 입력을 넣어 끝까지 실행하고 출력·스텝·레코드 변경·외부 효과를 돌려준 뒤 롤백한다(시험하는 사람 권한). 워크플로우 모의 실행 안의 액션은 게시한 버전으로 돈다
- **권한**: 워크플로우와 같다. 보기·초안·시험 `workflow_admin`, 스크립트 스텝 편집 `script_admin`·admin, 게시 admin
- **API** (`/api/v1/workflow/action`): `GET /`(목록: 이름·라벨·설명·사용·게시 버전·입력·출력·`used_by`), `GET|PUT /{id}/draft`(`definition`, `mod_count`), `POST /{id}/validate`, `POST /{id}/publish`(`notes`), `GET /{id}/versions`, `GET /{id}/usage`(부르는 워크플로우), `POST /{id}/simulate`(`definition?`, `inputs`) → 모의 실행 결과 + `outputs`

### 14.11 M8.4d-4b 상세 (2026-12-14, 기본안)
- **목록** `/app/workflow-actions` (메뉴 Workflows › Workflow Actions, baseline-system 1.25.0): 이름·라벨, 상태(비활성·게시·초안), 게시 버전, 부르는 게시 워크플로우 수. 새로 만들기(Table API로 name·label), 삭제(사용 중이면 서버의 409 메시지), 설정(범용 폼)
- **편집** `/app/workflow-action/:id`: 워크플로우 설계 화면의 스텝 트리·설정 패널을 그대로 쓴다. 액션 정의를 단계 하나짜리 정의로 바꿔 편집하고(입력·출력은 정의의 `action`에 두고 서버에 보내지 않음) 저장할 때 되돌린다
  - 위 카드는 트리거 대신 "입력과 출력": 입력(이름·라벨·타입·필수·기본값·선택값), 출력(이름·라벨·타입·값, 값 선택기)
  - 단계 추가·편집 없음. 스텝 추가 목록은 기본 액션과 if·switch·for_each·until·try만
  - 값 선택기는 `POST /api/v1/workflow/action/{id}/values`(`definition`, `step`) — `inputs.*`, 앞 스텝 출력, `run.*`
  - 검사 경로 `inputs[..]`·`outputs[..]`는 위 카드, `steps[..]`는 그 스텝에 표시
  - 도구 모음: 저장, 검사, 시험(입력 값 → 출력·스텝·레코드 변경·외부 효과), 게시(메모, admin만. 저장 안 한 변경은 먼저 저장)
  - 아래에 이 액션을 부르는 게시 워크플로우 목록
- **워크플로우 설계**: 스텝 추가에 "사용자 정의 액션". 게시한 활성 액션만 고를 수 있고, 고르면 그 액션의 입력 칸(필수는 `*`)이 생긴다(값 선택기 포함). 출력은 다음 스텝의 값 선택기에 나온다

### 14.12 M8.4e-1 상세 (2026-12-15 승인)
e는 둘로 나눈다. **e-1**: 실행 관리(상세·조작·보존). **e-2**: 저장한 시험, 실제 실행 시험.
- **목록** `/app/workflow-runs` (메뉴 Workflows › Workflow Runs, baseline-system 1.26.0): 워크플로우·상태·단계·레코드(sys_id)·시작 기간(사용자 시간대의 날짜)으로 검색. 기본은 다른 실행이 시작한 실행(갈래·subflow·액션)을 빼고 보여 준다. 워크플로우 목록의 진행 중·오류 건수가 이 화면으로 연결된다
- **상세** `/app/workflow-run/:id` · `GET /api/v1/workflow/run/{id}` (`workflow_admin`): 워크플로우·버전·상태·단계·오류·레코드·시작한 사람·실행 사용자·시각, 실행한 버전의 흐름 그림 위 지나간 스텝, 스텝 기록(상태·실행 사용자·소요 시간·입력·출력·오류, 앞 1,000건), 이 실행이 시작한 실행, 지금 할 수 있는 조작
- **조작** `POST /api/v1/workflow/run/{id}/retry|skip|cancel` (`{reason}` 필수, 1,000자까지, admin). 조작한 뒤의 상세를 돌려준다
  - 재시도: `error`·`needs_check` → 실패한 위치부터 다시 진행. 앞 스텝은 다시 실행하지 않는다(`needs_check`면 호출을 다시 보낸다)
  - 건너뛰기: 흐름이 다음 명령으로 그대로 이어지는 스텝(액션·subflow·사용자 정의 액션·wait)만. 스텝 기록은 `skipped`, 출력은 없다. 결과로 갈라지는 작업·결재·if 등은 409 `WORKFLOW_RUN_CANNOT_SKIP`
  - 취소: `running`·`waiting`·`error`·`needs_check` → 기존 취소 경로(열린 작업·결재·자식 실행도 취소)
  - 다른 실행이 시작한 실행은 부모에서 조작한다(409 `WORKFLOW_RUN_CHILD`). 상태가 맞지 않으면 409 `WORKFLOW_RUN_STATE`
  - 실행 사용자가 비활성이면 재시도·건너뛰기는 409 `WORKFLOW_RUN_USER_INACTIVE` (취소는 가능)
  - 조작 기록: 실행 기록에 `step_type=operation` 스텝(조작·실패한 스텝·조작한 사람·이유)을 남긴다
  - 담당자 변경은 작업 API(`task/{id}/assign`)를 그대로 쓴다
- **보존**: 속성 `vulnops.workflow.run.retention_days`(기본 180, 0이면 지우지 않음)가 지난 끝난 실행(`completed`·`cancelled`·`error`, `ended_on` 기준)과 그 스텝 기록을 매일 보존 작업이 지운다. `needs_check`와 작업·결재 기록은 남긴다

### 14.13 M8.4e-2a 상세 (2026-12-15, 기본안)
e-2는 둘로 나눈다. **e-2a**: 저장한 시험. **e-2b**: 실제 실행 시험.
- **저장**: `sys_workflow_test`(workflow, name — 워크플로우 안에서 유일, active, request, expected, last_result·last_message·last_run_on). 메타데이터라 캡처되어 워크플로우와 함께 이관한다. 마지막 결과는 캡처하지 않는다. Table API로 만들고 고친다(`workflow_admin`). 워크플로우를 지우면 함께 지운다
  - `request`: 모의 실행 조건 그대로 (`sys_id`·`values`·`inputs`·`outcomes`·`approvals`·`waits`·`event`)
  - `expected`: 적은 항목만 비교한다. `status`(끝 상태, 시작하지 않으면 `not_started`), `stages`(지나간 단계, 순서까지 같아야 함), `steps`(지나야 하는 스텝 — 작업·결재에서 고른 결과의 경로 확인), `values`(대상 레코드의 마지막 필드 값, 문자열로 비교)
- **실행** `POST /api/v1/workflow/{id}/tests/run` (`definition?`, `workflow_admin`) → `{results: [{sys_id, name, passed, error?, mismatches: [{path, expected, actual}]}]}`. 사용 중인 시험마다 모의 실행(시험하는 사람의 권한, 롤백)하고 마지막 결과를 남긴다
- **게시**: 검사를 통과한 초안으로 사용 중인 시험을 모두 실행하고 하나라도 실패하면 400 `WORKFLOW_TEST_FAILED` (`errors[].field` = `tests.{이름}.{항목}`). 시험은 게시 트랜잭션 밖에서 돌리고, 그 사이 초안이 바뀌었으면 409. 이전 버전으로 되돌리는 게시는 시험을 돌리지 않는다
- **화면**: 모의 실행 결과에서 "시험으로 저장"(이름만 받고 기대 결과는 그 결과로 채움: 끝 상태, 지나간 단계·스텝, 대상 레코드에서 바뀐 필드). 도구 모음 "시험" 패널: 목록·마지막 결과, 편집 중인 정의로 모두 실행, 다른 항목, 사용 여부, 기대 결과 JSON 편집, 삭제

### 14.14 M8.4e-2b 상세 (2026-12-15, 기본안)
- **켜기·권한**: 속성 `vulnops.workflow.live_test_enabled`(기본 false)가 켜 있고 admin만. 꺼져 있으면 409 `WORKFLOW_LIVE_TEST_DISABLED`. `GET /api/v1/workflow/live-test` → `{enabled}`(admin이고 켜 있을 때만 true)로 설계 화면이 버튼을 보인다
- **시작** `POST /api/v1/workflow/{id}/live-test` (`sys_id?`, `inputs?`) → `{run}`. 저장한 초안을 검사하고(게시할 때처럼 사용자 정의 액션 버전 고정) 실제 엔진으로 실행한다. 데이터 변경·외부 호출은 실제로 일어나고 작업·결재도 실제로 만든다
  - 대상은 기존 레코드만(트리거에 테이블이 있으면 `sys_id` 필수, 시험하는 사람이 읽을 수 있어야 함). 새 레코드를 만들면 게시한 버전도 함께 시작하기 때문이다
  - 트리거 조건과 이미 실행 중인지는 보지 않는다(수동 시작과 같다). 실행 사용자는 실제 실행과 같은 규칙(워크플로우의 run_as, 없으면 시작한 사람)
  - 화면은 편집 중인 정의를 먼저 초안으로 저장하고 시작한 뒤 실행 상세로 이동한다
- **실행 기록**: `sys_workflow_run.live_test_by`(시험한 사람), `definition`(시험한 정의), `version`은 비어 있다. 엔진은 `definition`이 있으면 그 정의로 진행한다. 갈래 자식은 같은 정의, subflow는 자기 게시 버전, 모든 자식이 `live_test_by`를 이어받는다. 진행 중인 시험의 보호 필드도 시험한 정의로 지킨다. 실행 상세·목록에 "실제 실행 시험"으로 표시한다
- **메일**: 시험 실행의 스텝을 진행하는 트랜잭션 동안(커밋 후 처리 포함) 등록하는 메일은 받는 사람을 시험하는 사람으로 바꾸고 제목 앞에 `[Live test to {원래 주소}]`를 붙인다. 그 사이 등록한 작업은 `sys_job.mail_to`로 표시를 이어받아 알림 작업 등에서도 바꾼다. 시험하는 사람의 주소가 없으면 보내지 않고 건너뛴 메일로 남긴다
  - 결재 알림은 엔진 밖에서도 나간다(다음 차수 요청, 기한 지남). 그래서 알림을 등록할 때 결재 문서의 실행이 시험인지 확인해 결재마다 바꾼다(`ApprovalListener.mailTo`)

## 15. 적용 예: 장애 처리
| 단계 | 들어갈 때 | 사람 | 자동 액션 | 다음 |
|---|---|---|---|---|
| 등록 | state=등록 | — | 할당 규칙으로 그룹 지정 → 그룹에 알림. 우선순위 1이면 병렬로 관리자 알림과 외부 메신저 API 호출 | 접수 |
| 접수 | state=접수 대기 | 그룹 구성원이 [접수] 또는 [반려]. 30분 넘으면 그룹 관리자에게 알림 | 접수한 사람을 담당자로 지정, 신청자에게 알림 | 처리 / 등록 |
| 처리 | state=처리 중 | 담당자가 [처리 완료](해결 내용 필수) 또는 [이관](다음 그룹 선택) | 외부 티켓 갱신 API 호출, 실패하면 3회 재시도 | 종료 / 접수 |
| 종료 | state=해결 | 신청자가 [확인] 또는 [다시 처리]. 3일간 응답이 없으면 종료 | 종료 시각 기록, 완료 알림 | 끝 / 처리 |

- 서비스 요청은 같은 구조에 결재와 이행 작업(하위 작업 병렬)을 더한다
- 장애·서비스 요청 테이블은 M14·M15에 생긴다. M8.4에서는 시험용 테이블로 이 흐름 전체를 검증한다

### 15.1 취약점 위험 수용 (x_vuln 1.3.0)
2026-12-08 승인한 내용을 유지한다. 2026-12-15 구현(M8.4f), 상세는 A-01 §3.1.
- 수동 트리거 "위험 수용 요청": open·in_progress이고 사유가 있을 때 analyst가 시작, 다른 `x_vuln.admin` 한 명이 결재 (결재 양식을 앱 패키지에 포함)
- 보호 필드 `state`, `accept_reason`, `severity`, `cvss_score`. `accepted` 전이는 워크플로우로만 하고 `task.approval`은 읽기 전용으로 바꾼다
- 전이 REST로 `state=6`을 보내면 409. 외부 시스템은 워크플로우 시작 API를 써야 한다

## 16. 구현 순서 (단계마다 상세 확정 → 구현 → PR)
| 순서 | 내용 | 확인할 수 있는 것 |
|---|---|---|
| 선행 M8.2 | 작업 큐, 이벤트, 예약 작업 (P-12) | 서버를 재시작해도 작업이 이어짐 |
| 선행 M8.3 | 알림 템플릿과 메일 (P-12) | 수신자 언어로 메일 발송 |
| 선행 M8.3a | 결재 (P-23) | 워크플로우 없이 결재 요청·승인·반려 |
| M8.4a | 엔진: 정의·버전·게시, 레코드·수동·API 트리거, 레코드 액션, if, 실행 기록 | API로 만든 자동화 실행 |
| M8.4b | 설계 화면, 목록, 검사, 게시, 모의 실행 | 화면에서 설계 → 시험 → 게시 |
| M8.4c | 단계, 작업, 결재 연결, 담당자 지정, 진행 표시줄, 내 작업 | 등록 → 접수 → 처리 → 종료 |
| M8.4d | 스크립트·REST·알림·사용자 정의 액션, 나머지 흐름 제어, 예약·이벤트 트리거, 기한, 오류 처리 | §15 예시 전체 |
| M8.4e | 저장한 시험, 실제 실행 시험, 실행 관리 조작, 보존 | 실패한 실행의 재시도 |
| M8.4f | x_vuln 1.3.0 | 위험 수용 결재 |

## 17. 인수 조건
### 설계·게시
- [ ] 관리자가 코드 없이 §15의 흐름을 설계하고 시험한 뒤 게시
- [x] 초안 저장은 운영 중인 버전에 영향이 없고, 검사나 저장한 시험이 실패하면 게시 거부 (M8.4b 검사, M8.4e-2a 저장한 시험)
- [ ] v2를 게시해도 v1로 시작한 실행은 v1로 완료, 이전 버전으로 되돌리기
- [ ] 게시한 워크플로우·액션을 다른 테넌트로 이관해 실행, Package Loader·Commit에서는 시작하지 않음
### 트리거·실행
- [ ] 생성·수정 트리거와 실행 빈도 4종, 중복 실행 처리, 예약·이벤트·수동·API 시작
- [ ] 저장이 롤백되면 실행이 생기지 않고, 실행 중 서버를 종료해도 레코드 변경이 중복·누락되지 않음
- [x] 워크플로우끼리 서로 시작하는 순환이 제한에서 멈춤 (M8.4a)
- [ ] 한 테넌트의 대량 실행이 다른 테넌트를 막지 않음
### 사람
- [x] 담당자 지정 6가지 방식과 예비 그룹, 그룹 작업을 두 명이 동시에 가져가면 한 명만 성공 (M8.4c-1: 5가지·예비 그룹·가져가기, M8.4d-1: 앞 스텝 값 방식 — 스크립트 방식은 스크립트 스텝 출력 + `value`로 대신한다)
- [x] 완료할 때 BR 검증에 실패하면 작업이 완료되지 않고 이유 표시 (M8.4c-1)
- [x] 결재 스텝이 문서를 만들고 승인·반려·회수 결과에 따라 이동, 결과의 필드 변경이 검증에 실패하면 결정도 저장되지 않음, 워크플로우 취소 시 결재 취소 (결재 규칙 자체는 P-23) (M8.4c-1)
- [x] 되돌아가기 후 다시 진행, 진행 표시줄에 처리자와 시각 표시, 보호 필드 직접 변경 409 (M8.4c-1·c-2)
### 액션·권한
- [x] 스크립트 → REST → 출력값으로 레코드 변경, 실패 시 재시도와 `try` 처리 (M8.4d-1)
- [x] 스크립트 스텝이 실행 사용자의 ACL을 따르고 샌드박스를 벗어나지 못함, 비활성 사용자면 실패 (M8.4d-1: 실행 사용자·샌드박스·외부 호출 금지 확인, M8.4e-1: 비활성 실행 사용자는 재시도 거부)
- [ ] 비밀 필드가 값 선택기·실행 기록·알림에 나오지 않음
### 시험·운영
- [x] 모의 실행 후 데이터·메일·외부 호출이 없음 (모의 실행 중 실행된 BR의 외부 호출 포함) (M8.4b)
- [x] 실패한 스텝부터 재시도하면 앞 스텝은 다시 실행되지 않음 (M8.4e-1)
- [ ] 다른 테넌트의 정의·실행·작업에 접근할 수 없음
### 취약점 앱
- [x] 위험 수용 요청 → 다른 관리자의 승인 → `accepted`, 반려 후 다시 요청, 직접 `state=6` 저장 거부

## 18. 범위 밖
- 자유 배치 캔버스 편집기, BPMN 가져오기·내보내기, AI 흐름 작성, 결정표 관리, 실행 중에 고르는 동적 흐름, 수신 메일 트리거, 외부 시스템 커넥터 묶음, 작업의 부재 중 위임, 메일에서 바로 완료, 포털 화면의 작업(M9 이후). 결재의 범위는 P-23

## 19. 결정 로그
- 2026-12-15: M8.4e-2b 상세 확정·구현 (§14.14, 기본안). 시험 실행은 게시 버전 없이 시험한 정의를 실행 기록에 둔다(초안이 바뀌어도 진행 중인 시험은 시작한 정의로 끝난다). 대상은 기존 레코드만 받는다. 메일 수신자 바꾸기는 스레드 표시를 트랜잭션 끝까지 유지하고 작업 큐로 이어 간다 — 커밋 후 보내는 결재 알림과 작업으로 미룬 알림까지 막기 위해서다. 원래 받을 사람은 제목에 남겨 수신자 설정을 확인할 수 있게 한다
- 2026-12-15: M8.4e-2a 상세 확정·구현 (§14.13, 기본안). 시험 조건은 모의 실행 요청을 그대로 저장해 모의 실행과 같은 경로로 돌린다. 기대 결과는 적은 항목만 비교해 시험이 다른 변경에 덜 깨지게 한다(`steps`는 포함 여부, `stages`는 순서까지). 시험은 시험하는 사람(게시하는 admin)의 권한으로 돈다. 마지막 결과는 캡처하지 않는 쓰기로 남겨 Update Set에 운영 기록이 섞이지 않게 한다. 되돌리기 게시는 이미 게시했던 정의라 시험을 건너뛴다(긴급 복구를 막지 않게)
- 2026-12-15: M8.4e-1 상세 확정·구현 (사용자 승인, §14.12). 실행 테이블은 감사하지 않으므로(`no_audit`) 조작 기록은 실행 기록의 `operation` 스텝으로 남긴다(누가·무엇을·왜, 실행 상세에서 보임). 재시도는 실패한 명령 위치부터 다시 진행한다 — parallel 갈래가 실패해 부모가 실패했으면 parallel 전체(모든 갈래)를 다시 시작한다. 건너뛰기는 결과에 따라 흐름이 갈라지지 않는 스텝만 허용한다. 비활성 실행 사용자 검사는 조작 때 미리 하고, 실행 중에는 기존대로 스텝이 실패한다
- 2026-12-14: M8.4d-4b 상세 확정·구현 (§14.11, 기본안). 액션 편집은 별도 편집기를 만들지 않고 워크플로우 설계 화면의 트리·설정 패널을 액션 모드(React 컨텍스트 `DesignerTargetContext`)로 다시 쓴다. 액션 정의는 단계 하나짜리 정의로 바꿔 편집한다. 값 선택기용으로 액션 값 목록 API를 추가했다(정의 끝 또는 스텝 앞에서 쓸 수 있는 값)
- 2026-12-08: 첫 초안(승인 중심) 작성·승인
- 2026-12-08: 전면 개정 (사용자 요청). 트리거·액션·흐름 정의·게시·시험·관리 기능을 갖춘 서비스나우 수준의 워크플로우로 범위를 넓힘. 첫 초안의 승인 규칙은 P-23 §5와 §15.1에 유지
- 2026-12-08: 승인 (사용자). 승인·반려는 별도 결재 기능(P-23)으로 분리해 연결한다. 작업 큐(M8.2)와 알림(M8.3)을 M8.4 앞으로 옮기고 Journal·첨부(M8.1)는 M14 뒤에 둔다. 설계 화면은 단계별 카드 방식(새 라이브러리 없음), 게시는 admin만
- 2026-12-14: M8.4d-4a 상세 확정·구현 (사용자 승인, §14.10). 액션 호출은 subflow와 같은 자식 실행으로 돈다(오류·취소·try·모의 실행을 같은 경로로, 대가는 호출마다 작업 한 번). 초안은 워크플로우 초안 테이블을 같이 쓰려 했으나 참조 필드가 워크플로우를 가리켜 `sys_workflow_action_draft`를 따로 둔다. 액션만 시험할 때 실행 기록이 워크플로우·버전을 참조하므로 롤백할 임시 워크플로우를 만든다(`workflow` 컬럼을 비울 수 있게 바꾸지 않는다). 액션 정의에서 대상 레코드를 쓰지 않게 해 테이블에 묶이지 않게 한다
- 2026-12-14: M8.4d-3b 상세 확정·구현 (§14.9, 기본안). 기한 작업은 작업을 만들 때의 기한을 담아 두고, 실행할 때 작업의 기한이 다르거나 이미 지남 표시가 있으면 하지 않는다(같은 기한을 두 번 처리하지 않게). 기한 시각은 초 단위로 맞춘다(DB 정밀도와 비교 일치). 하위 작업 완료는 다른 저장의 BR after 경로에서 같은 트랜잭션으로 본다(조건 wait와 같다). 실행 취소 때 하위 작업을 지우지 않는다(업무 레코드는 사람이 정리)
- 2026-12-14: M8.4d-3a 상세 확정·구현 (사용자 승인, §14.8). d-3을 마이그레이션 없는 트리거(d-3a)와 기한·하위 작업(d-3b)으로 나눈다. 예약 일정은 P-12와 같은 값·계산을 쓰고, 작업 큐가 워크플로우를 직접 알지 않게 `ScheduleSource` 인터페이스로 일정을 받는다. 예약 대상이 1,000건을 넘으면 일부만 시작하지 않고 오류로 한다(for_each와 같은 원칙). 예약 회차는 레코드마다 시작을 따로 커밋한다(한 건의 실패가 나머지를 되돌리지 않게)
- 2026-12-14: M8.4d-2b 상세 확정·구현 (§14.7). 갈래·subflow는 자식 실행으로 만든다(작업 큐의 그룹 키가 실행마다라서 갈래가 서로 막지 않고, 작업·wait·결재가 실행 하나에 묶이는 지금 구조를 그대로 쓴다). 갈래는 부모 context를 복사해 시작하고 끝날 때 그 갈래의 스텝 출력과 바꾼 변수만 합친다. 단계 이동·종료는 부모만(갈래끼리 단계가 엇갈리지 않게). 진행 표시줄·기록은 부모 실행만 보인다
- 2026-12-14: M8.4d-2a 상세 확정·구현 (사용자 승인, §14.6). d-2를 실행 하나 안의 흐름(d-2a)과 자식 실행이 필요한 parallel·subflow(d-2b)로 나눈다. switch는 새 명령 없이 if로 펼친다. 반복 목록이 상한을 넘으면 자르지 않고 오류로 한다(일부만 처리하고 성공으로 보이는 것을 막으려고). 조건 wait는 작업의 `complete_when`과 같이 저장 뒤 훅에서 system 권한으로 본다
- 2026-12-14: M8.4d-1 상세 확정·구현 (사용자 승인, §14.5). Script Include 호출은 별도 액션 없이 스크립트 스텝에서 `include()`로 한다. REST는 트랜잭션 밖의 별도 작업으로 호출하고(ADR-011 결정 3), 호출 중 서버가 꺼진 실행의 정리는 작업 큐 정리(`reconcile`)에서 실행 기록을 직접 바꾼다(테넌트 요청 문맥이 없고, 실행 기록은 엔진만 쓰는 운영 테이블이라 작업 큐 상태 예외와 같이 둔다). 처리하지 못한 오류 알림은 이벤트가 아니라 호출형 알림으로 보낸다(알림 수신자에 Role이 없어서 엔진이 `workflow_admin` 사용자를 넘긴다). 작업노트 액션은 M8.1 뒤
- 2026-12-14: M8.4c-2 상세 확정·구현 (사용자 승인, §14.4). 폼 영역은 번들의 `tabs.workflow`로 켜서 워크플로우 없는 폼은 요청을 더 하지 않는다. 목록의 현재 단계는 딕셔너리 필드가 아닌 가상 컬럼으로 두고 값은 화면의 행만 따로 묻는다(실행 테이블과 조인하는 Table API 확장을 피하려고). 작업 결과 처리는 업무 폼에서만 한다
- 2026-12-10: M8.4c 상세 확정 (사용자 승인, §14.3). c-1(서버·설계)과 c-2(업무 화면)로 나눈다. 하위 작업·작업 기한·스크립트 담당자 지정은 M8.4d. 보호 필드는 정의의 `protected_fields`로 두고 그 워크플로우의 실행이 진행 중인 레코드에만 적용한다. 작업 완료·결재 결과는 같은 트랜잭션에서 다음 스텝 작업을 등록한다(ADR-011). `go_to_stage`는 앞 단계로만 간다(값 선택기·검사의 "앞에서 나온 값" 규칙을 지키기 위해)
- 2026-12-10: M8.4b 상세 확정·구현 (사용자 승인, §14.2). 모의 실행은 시험하는 사람의 권한으로 모든 스텝을 실행하고 `run_as`·`run_as_system`은 결과에 알리기만 한다. 외부 호출은 보내지 않고 `200`·빈 본문으로 대신하고 목록으로 보여 준다(오류로 처리하면 BR이 실패해 흐름이 실제와 달라진다). 실행 목록·상세 전용 화면은 M8.4e. 흐름 그림은 CSS 세로 그림(새 라이브러리 없음)
- 2026-12-10: M8.4a 상세 확정·구현 (사용자 승인, §14.1). 수동 트리거의 폼 버튼은 진행 표시줄과 함께 M8.4c에 만들고 M8.4a는 서버 API만 둔다. 수동·API 트리거는 `roles`의 Role만 시작하고 비우면 admin만 (`run_as` 지정 워크플로우를 아무나 시작해 다른 사용자 권한으로 실행하는 것을 막기 위해). 설계 화면(M8.4b) 전에는 초안을 API로만 편집한다
- 2026-12-10: 구현 세부. 실행은 정의를 명령 목록으로 펼쳐 위치만 기억한다(같은 버전 안에서 고정). 스텝 하나가 작업 하나이고 실패한 스텝은 savepoint로 그 스텝의 변경만 되돌린다. 초안 API의 `mod_count`는 초안이 없으면 0이다. system 저장(실행 사용자 없음)에서 시작하려면 워크플로우에 `run_as`가 있어야 하며 없으면 syslog에 남기고 시작하지 않는다
- 2026-12-09: 알림 전송 액션은 템플릿과 수신자를 직접 지정하지 않고 P-12 §B의 알림을 골라 호출한다. 추가 수신자와 변수만 넘긴다 (사용자 승인, P-12 §B)

## 20. 비교에 쓴 자료 (2026-12-08 확인)
- [Workflow Studio flow logic](https://www.servicenow.com/docs/r/build-workflows/workflow-studio/flow-logic.html)
- ServiceNow SDK 4.7.1 문서 사본: [트리거 API](https://app.unpkg.com/@servicenow/sdk@4.7.1/files/docs/api/flow/trigger-api.md), [트리거 가이드](https://app.unpkg.com/@servicenow/sdk@4.7.1/files/docs/guides/wfa-trigger-guide.md). 실행 빈도의 뜻이 두 문서에서 서로 달라 §4.1은 자체 정의로 했다
- 검색 요약으로만 확인: [게시·실행 구조](https://www.servicenow.com/docs/r/build-workflows/workflow-studio/flow-designer-arch-overview.html), [액션](https://www.servicenow.com/docs/r/zurich/build-workflows/workflow-studio/exploring-actions.html), [Stage와 Activity](https://www.servicenow.com/docs/r/yokohama/build-workflows/workflow-studio/process-automation-designer-lanes-activities.html)

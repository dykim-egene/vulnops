# 클라이언트 스크립트 API 레퍼런스

> Client Script(`sys_client_script`)와 전역 UI Script(`sys_ui_script`)에서 쓰는 API. P-08 §8 / ADR-003.
> 스크립트는 폼 전용 **Web Worker** 안에서만 실행된다. DOM·쿠키·토큰·네트워크(`fetch` 등)에 접근할 수 없고, 폼은 `form` 객체로만 다룬다.
> Monaco 자동완성 정의: `client/src/platform/script/types/client.d.ts` (이 문서와 함께 갱신).

## 스크립트 형태
```js
// type=onLoad
function onLoad() {
  if (form.isNewRecord()) form.setValue('state', 'open');
}

// type=onChange, field=severity
function onChange(oldValue, newValue, isLoading) {
  if (isLoading) return;
  form.setMandatory('justification', newValue === 'CRITICAL');
}

// type=onSubmit — boolean 또는 Promise<boolean>. false면 저장 중단
async function onSubmit(action) {            // action: 'insert' | 'update'
  const ok = await form.callInclude('x_vuln.FindingAjax', 'canClose', { sys_id: form.getSysId() });
  if (!ok) form.addErrorMessage('열린 조치 작업이 있어 닫을 수 없습니다.');
  return ok === true;
}
```
- 스크립트마다 별도 함수 스코프에서 실행된다. 공통 함수는 전역 UI Script(`global=true`)에 정의한다 (Client Script보다 먼저 로드).
- 시간 제한: onLoad·onChange 호출 1건 1초, onSubmit 전체 10초. 초과하면 그 폼 세션에서 해당 스크립트가 비활성화된다.

## form API
### 값
| 메서드 | 설명 |
|---|---|
| getValue(field) | Table API 값과 같은 타입: 숫자 → number, boolean → boolean, 그 밖(문자열·sys_id·날짜 ISO-8601 UTC·decimal) → string, 값 없음 → null |
| getDisplayValue(field) | 표시값(reference·choice 라벨, 날짜는 사용자 TZ·테넌트 형식 문자열) |
| setValue(field, value, [displayValue]) | 값 변경 → UI Policy 재평가 + 그 필드 onChange 실행(연쇄 깊이 5). reference는 displayValue 생략 시 메인 스레드가 조회. 읽기전용(ACL·딕셔너리) 필드는 무시하고 경고 |
| clearValue(field) | `setValue(field, null)` |
| isNewRecord() / getSysId() / getTableName() / getViewName() | sysId는 새 레코드면 null |

### 필드 상태
| 메서드 | 설명 |
|---|---|
| setVisible(field, bool) / setMandatory(field, bool) / setReadOnly(field, bool) | 우선 규칙은 P-08 §7 (ACL·딕셔너리 읽기전용 해제 불가, 딕셔너리 필수 해제 불가, 빈 필수 필드는 숨김·읽기전용 무시) |
| isVisible(field) / isMandatory(field) / isReadOnly(field) | 현재 적용 상태 |
| getLabel(field) | 딕셔너리 라벨 |
| addOption(field, value, label) / removeOption(field, value) / clearOptions(field) | choice 필드 선택지 조정(화면만). 서버는 sys_choice 목록 밖 값을 거부한다 |

### 메시지
| 메서드 | 설명 |
|---|---|
| showFieldMsg(field, message, [type]) / hideFieldMsg(field) | type: `info`(기본) / `warning` / `error` |
| addInfoMessage(message) / addErrorMessage(message) / clearMessages() | 폼 상단 |
- 메시지는 최대 1000자 일반 텍스트로 렌더링한다 (HTML 해석 안 함).

### 사용자·서버
| 메서드 | 설명 |
|---|---|
| getUser() | `{ sys_id, user_name, name }` |
| hasRole(role) | 유효 Role 포함 여부 (admin은 항상 true). 화면 UX용 — 권한 판단은 서버 ACL |
| callInclude(apiName, method, [params]) | `Promise<unknown>`. `POST /api/v1/ajax/{apiName}/{method}`(P-06)를 사용자 권한으로 호출. `client_callable=false`·execute ACL 거부·오류는 reject(`{status, code, message}`). 폼당 동시 4건·분당 60건 |

### 다국어 (P-19)
| 함수 | 설명 |
|---|---|
| getMessage(key, [args]) | 사용자 언어 문구(`sys_ui_message`). 키를 그 Client Script의 **Messages** 필드에 한 줄에 하나씩 적어 두면 폼과 함께 전달된다. 적지 않았거나 없는 키는 key를 그대로 돌려준다. `args`는 배열 또는 값 하나이며 `{0}`, `{1}` 자리에 들어간다 |
- Client Script에서만 쓸 수 있다. 전역 UI Script의 공통 함수에는 문구를 인자로 넘긴다.
- `console.log/info/warn/error`는 브라우저 콘솔에 `[client-script {name}]` 접두어로 출력된다.

## 쓸 수 없는 것
`document`, `window`, `localStorage`, 쿠키, `fetch`/`XMLHttpRequest`/`WebSocket`/`EventSource`, `importScripts`, `Worker`/`SharedWorker`, 다른 출처 `import()`, `indexedDB`, 타이머 기반 장기 작업(제한 시간 초과). 서버 데이터는 `callInclude`로만.

## 메시지 프로토콜 (구현 참고)
Worker ↔ 메인 스레드 `postMessage`. 메인 스레드는 `op` 허용 목록·인자 타입·길이를 검증하고 그 외는 버린다.

| 방향 | 메시지 | 내용 |
|---|---|---|
| 메인 → Worker | `init` | `{ scripts:[{sys_id,name,type,field,script}], ui_scripts:[{sys_id,name,script}], state:{필드: FieldSnapshot}, user:{sys_id,user_name,name,roles}, record:{table, sys_id, view, is_new} }` |
| 메인 → Worker | `run` | `{ id, script_sys_id, event: 'load'\|'change'\|'submit', field?, old?, new?, is_loading?, action? }` — 스크립트 1건씩 (시간 초과 스크립트를 특정하기 위해) |
| 메인 → Worker | `sync` | `{ fields: {필드: FieldSnapshot} }` — 실행 직전에 바뀐 필드만 (사용자 입력·정책 적용 결과) |
| 메인 → Worker | `include_result` | `{ call_id, ok, result \| error:{status,code,message} }` |
| Worker → 메인 | `ready` | init 처리(UI Script 로드·Client Script 컴파일) 완료 |
| Worker → 메인 | `cmd` | `{ op, args }` — op: setValue, setVisible, setMandatory, setReadOnly, addOption, removeOption, clearOptions, showFieldMsg, hideFieldMsg, addInfoMessage, addErrorMessage, clearMessages, log |
| Worker → 메인 | `include` | `{ call_id, api_name, method, params }` (JSON 직렬화 가능 값, 64KB 이하) |
| Worker → 메인 | `done` | `{ id, result? }` (submit은 boolean) |
| Worker → 메인 | `error` | `{ id?, script_sys_id, message, line?, column? }` |
- `FieldSnapshot`: `{ value, display, label, visible, mandatory, readOnly }` (UI Policy·우선 규칙을 적용한 실제 상태).
- 메인 스레드는 스크립트를 하나씩 직렬로 실행한다 (`run` → `done`/`error`/시간 초과). onLoad·onChange는 반환 Promise를 기다리지 않는다 (거부는 오류로 기록).
- 구현: `client/src/platform/script/` — `workerProtocol.ts`(형식), `clientScriptWorker.ts`(전역 제거·진입점), `clientScriptRuntime.ts`(form API), `workerBridge.ts`(검증·시간 제한·호출 한도).

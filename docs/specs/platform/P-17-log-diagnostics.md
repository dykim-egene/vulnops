# P-17: 시스템 로그 + 시스템 진단

> 상태: APPROVED (2026-12-24, §C.3 제안대로) · 1단계 로그 서버 DONE · 마일스톤: M9 · 참조: P-03, P-04(로그인), P-05, P-06(syslog), P-10 §5(API 로그), P-12 §A(작업 큐·보존 기간), P-19, ADR-001, ADR-008
> 명칭: 테이블·API 이름은 현재 규칙대로 두고 서비스나우 고유 명칭 대체는 M12(ADR-007, `syslog` → `sys_log`)에서 한다.

## 목적
- 고객 관리자가 서버에 접속하지 않고 **무엇이 실패했는지**(§A 로그)와 **지금 설정·데이터에 문제가 있는지**(§B 진단)를 화면에서 확인한다.
- 이미 있는 기록을 다시 만들지 않는다. 빠진 기록만 더하고 서로 연결한다.

### 지금 있는 것과 빠진 것
| 기록 | 지금 | 빠진 것 |
|---|---|---|
| 스크립트·워크플로우·SLA 등의 로그 | `syslog`, 목록 화면, 보존 90일 | 어느 요청·작업에서 나왔는지 알 수 없다 |
| 처리하지 못한 서버 오류(500) | 컨테이너 로그에만 | 고객 관리자가 볼 수 없다 |
| 로그인 성공·실패 | 컨테이너 로그, `sys_user`의 마지막 로그인·실패 횟수 | 이력(언제, 어느 IP, 왜 실패했는지) |
| 연계 API 호출 | `sys_api_log`(요청 ID 포함) | 요청 ID가 연계 API에만 있어 `syslog`와 연결되지 않는다 |
| 작업·메일·워크플로우 실행 | `sys_job`, `sys_email_log`, `sys_workflow_run` | 화면이 흩어져 있어 실패를 한눈에 볼 수 없다 |
| 데이터·설정 정합성 | 없음 (외래 키가 없고 삭제할 때 참조를 검사하지 않음, P-02) | 끊어진 참조, 깨진 설정을 찾을 방법 |

---

## §A 시스템 로그

### A.1 요청 ID
- 모든 `/api/**`·`/oauth/**` 요청에 서버가 요청 ID(UUID)를 만들고 응답 헤더 `X-Request-Id`로 준다. **클라이언트가 보낸 값은 쓰지 않는다**(로그 위조 방지)
- `IntegrationApiFilter`가 따로 만들던 ID는 이 값으로 바꾼다. 그래서 `sys_api_log`와 `syslog`가 같은 ID로 이어진다
- 서버 로그(컨테이너)의 MDC에도 넣는다. 요청이 끝나면 지운다
- 작업 큐에서 실행한 로그는 요청 ID 대신 `job:{작업 sys_id}`를 남긴다
- 500 오류 응답(Problem Details, 스크립트 오류 포함)에 `request_id`를 넣고, 화면의 오류 안내에 "문의할 때 이 번호를 알려 주세요"로 보인다

### A.2 syslog 확장
| 필드 | 타입 | 설명 |
|---|---|---|
| request_id | string(64) | 새 컬럼. 요청 ID 또는 `job:{sys_id}`. 색인. 이전 기록은 빈 값 |

- 최소 기록 수준: 시스템 속성 `vulnops.syslog.min_level`(debug·info·warn·error, 기본 `debug` = 지금과 같음). 이보다 낮은 로그는 저장하지 않는다. 백그라운드 스크립트의 화면 출력에는 영향이 없다
- 한 실행 200건·메시지 4,000자 상한은 그대로다

### A.3 처리하지 못한 서버 오류
- 어떤 처리기도 잡지 못한 예외는 500 `INTERNAL_ERROR` 일반 메시지 + `request_id`로 답한다
- `syslog`에 `level=error`, `source=server`로 남긴다. 메시지는 **예외 클래스, HTTP 메서드, 경로(쿼리 제외)**뿐이다. 예외 메시지에는 SQL이나 입력값이 들어갈 수 있으므로 남기지 않는다. 스택트레이스는 지금처럼 컨테이너 로그에만 있고 요청 ID로 찾는다
- 테넌트를 알 수 없는 요청(로그인 전 등)의 오류는 컨테이너 로그에만 남긴다
- 같은 테넌트에서 같은 예외·API(경로의 sys_id 같은 값은 구분하지 않음)가 반복되면 1분에 한 건만 남기고, 다음 기록에 생략한 건수를 적는다(메모리, 단일 인스턴스)
- 실패한 작업(`sys_job`이 `failed`·`needs_check`가 될 때)도 `source=job:{종류}`로 한 줄 남긴다. 재시도 예정이면 남기지 않는다. 실패 이유는 업무 값이 들어 있을 수 있어 작업 레코드(admin만 읽음)에만 두고 로그에는 작업 이름만 적는다

### A.4 로그인 기록 — sys_login_log (운영: update_synch=false, no_audit=true)
| 필드 | 타입 | 설명 |
|---|---|---|
| user | reference(sys_user) | 없는 사용자면 빈 값 |
| event | choice | `login` / `login_failed` / `logout` / `token_reuse`(refresh token 재사용 감지로 세션 폐기) |
| reason | choice | 실패 이유: `unknown_user` / `bad_password` / `locked` / `inactive`(비활성·연계 사용자, 비밀번호가 없는 사용자) |
| client_ip | string(45) | |
| user_agent | string(255) | |
| request_id | string(64) | |

- **없는 사용자로 실패하면 입력한 이름을 저장하지 않는다.** 이름 칸에 비밀번호를 잘못 입력하는 일이 있기 때문이다. 지금 컨테이너 로그에 남는 이 이름도 함께 없앤다
- 로그인 응답은 지금과 같다. 실패 이유는 admin만 로그에서 본다. 기록은 로그인 결과가 정해진 뒤 별도 트랜잭션으로 쓰고, 기록에 실패해도 로그인은 막지 않는다
- 속도 제한(P-04: 같은 IP+테넌트 분당 20회)에 걸린 시도는 기록하지 않는다. 공격으로 기록이 끝없이 쌓이지 않게 한다
- 주소와 테넌트가 다른 요청·없는 테넌트는 남길 테넌트가 없으므로 컨테이너 로그에만 남긴다
- 연계(OAuth) 토큰 발급은 이미 `sys_api_log`에 있고, elevate·impersonate는 `sys_audit`에 있으므로 넣지 않는다
- 보존: `vulnops.login_log.retention_days`(기본 180일, 0이면 지우지 않음). P-12 §A.6의 정리 작업에 대상을 더한다

### A.5 화면
- 시스템 로그 목록·폼에 `request_id`를 더하고, 폼 패널 **같은 요청의 기록**에 같은 ID의 `syslog`·`sys_api_log`·`sys_login_log`를 시간순으로 보인다. `job:` ID면 그 작업으로 가는 링크를 보인다. 사용자가 읽을 수 없는 테이블은 빠진다
- 메뉴 "시스템 로그"(roles `admin`): 전체 로그 / 오류(`level=error`) / 로그인 기록 / 실패한 로그인 / 연계 API 호출 기록 / 메일 발송 기록 / 시스템 진단(§B). 기존 메뉴의 모듈은 그대로 두고 링크만 모은다
- `script_admin`은 지금처럼 "스크립트" 메뉴에서 시스템 로그를 본다

### A.6 권한
- `syslog` read: admin·script_admin (지금과 같음). `sys_login_log` read: admin
- 두 테이블 모두 쓰기는 서버만 한다(`SYSTEM_MANAGED_TABLES`). admin도 화면·API로 고치거나 지울 수 없다

---

## §B 시스템 진단

### B.1 화면
`/app/diagnostics` (admin). 두 부분으로 나눈다.
1. **현황**: 열 때마다 가볍게 조회한다
2. **점검**: [점검 실행]으로 작업을 등록하고 결과를 저장한다. 마지막 결과를 보인다

### B.2 현황
| 구역 | 내용 |
|---|---|
| 버전 | 서버 버전, 환경 이름, 설치된 기본 패키지·앱의 이름과 버전 |
| 최근 24시간 | `syslog` 오류·경고 수, 실패한 로그인 수, 서버 오류(500) 수, 실패한 메일 수 |
| 작업 큐 | 대기·실행 중·실패·확인 필요 건수, 가장 오래 기다린 작업의 대기 시간 |
| 워크플로우 | 오류·확인 필요 상태인 실행 수 |
| 저장 공간 | 이 테넌트의 전체 크기와 큰 테이블 20개(이름, 추정 행 수, 크기) |

- 숫자를 누르면 같은 조건의 목록으로 간다
- 행 수는 PostgreSQL 통계의 추정값이다(정확한 count는 큰 테이블에서 느리다). 화면에 "추정"이라고 적는다
- **다른 테넌트의 정보와 서버 전체 상태(메모리, 연결 풀, 전체 작업 수)는 보이지 않는다.** 여러 고객이 서버를 함께 쓰기 때문이다(ADR-008)

### B.3 점검 항목
| 코드 | 찾는 것 | 심각도 |
|---|---|---|
| `dictionary_mismatch` | 딕셔너리에 있는데 물리 테이블·컬럼이 없음, 또는 그 반대 | error |
| `broken_reference` | 가리키는 레코드가 없는 reference 값 (테이블·필드별 건수와 예시 5건의 sys_id) | warning |
| `script_syntax` | 활성 스크립트의 구문 오류 | error |
| `missing_include` | 없거나 비활성인 Script Include를 `include()`하는 스크립트 | error |
| `table_without_acl` | record read 규칙이 없어 기본 규칙(admin만)이 적용되는 앱 테이블 | info |
| `schedule_user` | 실행 사용자(`run_as`)가 없거나 비활성인 활성 예약 작업 | error |
| `request_form` | 대상 테이블·필드가 없어진 활성 요청 양식 (P-15 `FORM_UNAVAILABLE`) | error |
| `orphan_translation` | 원래 레코드가 없는 `sys_translated_text` 번역 (P-19에서 미룬 항목) | info |

- 점검은 읽기만 한다. **자동으로 고치지 않는다**
- 예외로 `orphan_translation`만 [정리] 버튼을 둔다. 확인 창에 건수를 보이고, 지우기는 레코드 엔진을 거쳐 감사에 남긴다
- 점검 항목은 서버 코드의 `DiagnosticCheck` 하나당 하나다. 앱이 항목을 추가하는 기능은 범위 밖

### B.4 실행
- 작업 종류 `diagnostics.run`(외부 방식, 재실행 안전). 점검 결과를 보려고 데이터를 바꾸지 않으므로 모든 점검은 **읽기 전용 트랜잭션**에서 한다
- 항목마다 제한 시간 60초, 전체 10분. 시간을 넘긴 항목은 `timeout`으로 남기고 다음 항목으로 간다. 하나가 실패해도 나머지는 계속한다
- 같은 테넌트에서 동시에 하나만 실행한다. 실행 중에 다시 누르면 409 `DIAGNOSTICS_RUNNING`
- 점검은 테넌트 전체를 봐야 하므로 system 컨텍스트로 읽는다. 대신 결과에는 **레코드의 값을 넣지 않고** 테이블·필드·sys_id·건수만 넣는다
- SQL 식별자는 딕셔너리 화이트리스트를 거쳐 인용하고, 물리 컬럼 조회(`information_schema`)는 테넌트 스키마로 한정한다

### B.5 데이터 모델
#### sys_diagnostic_run (운영: update_synch=false, no_audit=true)
| 필드 | 타입 | 설명 |
|---|---|---|
| state | choice | `queued` / `running` / `completed` / `failed` |
| started_at, finished_at | glide_date_time | |
| error_count, warning_count, info_count | integer | 문제를 찾은 항목 수 |
| results | json | 항목별 `{code, status(ok·found·timeout·failed), severity, total, findings[]}`. findings는 항목마다 100건까지, total은 전체 건수 |

- 실행 사용자와 시각은 표준 컬럼을 쓴다. 쓰기는 진단 서비스만 한다(`SYSTEM_MANAGED_TABLES`). read는 admin
- 최근 20회만 남기고 새 실행이 끝날 때 오래된 것을 지운다
- 서버가 꺼져 끝나지 못한 실행은 `failed`로 정리한다 (가져오기 작업과 같은 방식)

### B.6 API (모두 admin, 아니면 403)
| Method | Path | 설명 |
|---|---|---|
| GET | /api/v1/diagnostics/status | 현황 (§B.2) |
| POST | /api/v1/diagnostics/runs | 점검 실행 → 202 `{result: {sys_id}}` |
| GET | /api/v1/diagnostics/runs/latest | 마지막 실행과 결과 (없으면 `result: null`) |
| POST | /api/v1/diagnostics/orphan-translations/cleanup | 남은 번역 정리 → `{result: {deleted}}` |
| GET | /api/v1/logs/related?request_id= | 같은 요청의 기록 (§A.5). admin·script_admin, 테이블마다 read ACL 적용 |

- OAuth 연계 토큰의 허용 경로에는 넣지 않는다 (P-10 §5.4)
- 항목 이름·설명은 문구 키로 두고 `lang-ko`에 한국어를 넣는다. 로그 메시지 자체는 영어로 고정한다 (P-19)

---

## §C 구현과 승인

### C.1 구현 순서
1. (DONE 2026-12-24) **로그 서버**: 요청 ID, `syslog.request_id`·최소 수준, 서버 오류·작업 실패 기록, `sys_login_log`, 보존 정리 (Flyway + baseline-core·security·system·lang-ko)
2. **로그 화면**: 메뉴, 목록·폼, 같은 요청의 기록 패널, 오류 안내의 요청 번호 (baseline-system·lang-ko)
3. **진단**: 현황 API, 점검 항목·작업, `sys_diagnostic_run`, 화면

### C.2 인수 조건
로그
- [x] 모든 API 응답에 `X-Request-Id`가 있고, 클라이언트가 보낸 값은 쓰이지 않는다
- [x] BR에서 `gs.error`를 남긴 요청의 응답 ID로 그 `syslog`를 찾을 수 있다. 연계 요청이면 `sys_api_log`와 ID가 같다
- [x] 처리하지 못한 예외는 500 + `request_id`이고, 응답과 `syslog` 어디에도 예외 메시지·SQL·스택트레이스가 없다
- [x] 로그인 성공·비밀번호 오류·잠금·비활성이 이유와 함께 기록된다. 없는 사용자로 실패한 기록과 서버 로그에 입력한 이름이 없다
- [x] 로그인 기록을 쓰지 못해도 로그인은 성공한다
- [x] admin이 아닌 사용자는 로그인 기록을 읽을 수 없고, admin도 로그를 고치거나 지울 수 없다
- [x] 보존 기간이 지난 로그인 기록이 지워지고, 속성이 0이면 남는다
- [x] 다른 테넌트의 오류·로그인이 섞이지 않는다

진단
- [ ] 새로 만든 테넌트와 x_vuln을 설치한 테넌트에서 점검하면 error 항목이 0건이다
- [ ] 항목마다 일부러 만든 문제를 찾아낸다 (참조 대상 삭제, 구문 오류, 없는 include, 비활성 실행 사용자 등)
- [ ] 항목 하나가 시간을 넘기거나 실패해도 나머지 결과가 저장된다
- [ ] 결과에 레코드의 값이 없고, 점검 전후로 업무 데이터가 바뀌지 않는다
- [ ] admin이 아니면 403, 실행 중 다시 실행하면 409
- [ ] 현황에 다른 테넌트나 서버 전체의 수치가 없다

### C.3 승인 때 정한 것 (2026-12-24, 제안대로)
| # | 질문 | 제안 |
|---|---|---|
| Q1 | 로그인 기록에 IP·브라우저 정보를 남길까 (개인정보에 해당할 수 있음) | 남긴다. 의심스러운 접속을 찾는 데 필요하다. admin만 읽고 180일 뒤 지운다 |
| Q2 | `syslog` 최소 기록 수준의 기본값 | `debug`(지금과 같음). 이미 쓰는 스크립트의 로그가 갑자기 사라지지 않게 한다 |
| Q3 | 진단을 매일 자동으로 돌릴까 | 처음에는 버튼으로만. 실제 데이터에서 걸리는 시간을 본 뒤 정한다 |
| Q4 | 찾은 문제를 자동으로 고치는 기능 | 남은 번역 정리만. 끊어진 참조는 업무 데이터라 사람이 판단한다 |
| Q5 | 오류가 많아지면 관리자에게 메일을 보낼까 | 이번에는 넣지 않는다. 화면으로 먼저 확인하고 M10에서 서버 감시와 함께 정한다 |

### C.4 범위 밖
- 서버 전체 상태(메모리·CPU·연결 풀)와 운영자용 화면, 지표 수집, 로그 외부 전송(CloudWatch 등): M10·M11
- 일반 사용자의 화면 사용 기록(어떤 레코드를 봤는지), 느린 요청·느린 쿼리 분석
- 로그 전문 검색 (P-21), 로그 내보내기 전용 기능
- 삭제할 때 참조를 막거나 함께 지우는 규칙(cascade). 진단은 이미 생긴 것만 찾는다

### C.5 결정 로그
- 2026-12-24: 초안
- 2026-12-24: 승인 (사용자). Q1~Q5 제안대로
- 2026-12-24: 1단계 구현 (baseline-core 1.43.0 / baseline-security 1.28.0 / baseline-system 1.38.0 / lang-ko 1.46.0, `V202701031000__system_log.sql`, `common/RequestId`, `config/RequestIdFilter`, `platform/log/`, `SystemLogTests`·`LoginLogTests`)
  - 요청 ID는 서버 로그의 MDC 한 곳에만 둔다. `SyslogWriter`가 거기서 읽으므로 기록을 남기는 코드는 바꾸지 않았다
  - `ServerErrorHandler`는 모든 예외를 잡되 인증·인가 예외, 상태 코드가 정해진 예외, 끊어진 연결은 원래 처리로 넘긴다. 다른 처리기보다 뒤에 오도록 `ApiExceptionHandler`에 순서를 정했다
  - 컨트롤러 밖(필터)에서 난 오류는 시스템 로그에 남지 않고 컨테이너 로그에만 남는다. 응답 헤더의 요청 ID는 있다
  - 로그아웃·토큰 재사용은 세션마다 한 번만 남긴다. 같은 토큰을 되풀이해 보내도 기록이 쌓이지 않는다
  - 한계: `client_ip`는 프록시 뒤에서 프록시 주소가 남는다. 신뢰 프록시 처리는 M10에서 한다

# Claude Code 토큰·컨텍스트 절약 가이드 (사용자용)

> CLAUDE.md에는 Claude가 지킬 규칙만 넣었다. 이 문서는 **사람이 Claude Code를 운영하는 습관**이다.
> 근거: Claude Code 공식 문서 "Manage costs effectively", "How Claude remembers your project"
> (code.claude.com/docs/en/costs, code.claude.com/docs/en/memory)

## 1. 토큰이 어디서 나가나
- 메시지를 보낼 때마다 지금까지의 대화 전체 + CLAUDE.md + 로드된 rules + 읽은 파일 내용이 함께 처리된다. **대화가 길어질수록 같은 질문도 비싸진다.**
- 고정비: 루트 CLAUDE.md, `paths` 없는 rules(`security.md`). 그래서 루트는 200줄 이하, 나머지는 경로별 rules·spec·skill로 나눠 두었다.
- 변동비: Claude가 읽은 파일, 명령 출력(테스트 로그 등), 생각(thinking) 토큰.

## 2. 세션 운영 (효과가 가장 큼)
| 습관 | 방법 |
|---|---|
| 1 세션 = 1 작업 단위 | "P-01 Flyway 마이그레이션"처럼 spec 하나 또는 그 일부만 |
| 작업이 바뀌면 비우기 | `/clear` (전에 `/rename p01-migration` 하면 `/resume`으로 다시 찾기 쉬움) |
| 길어진 세션 압축 | `/compact 현재 spec, 변경 파일, 실패 테스트만 유지` |
| 현황 확인 | `/context`(무엇이 컨텍스트를 차지하는지), `/usage`(사용량) |
| 상태를 파일에 남기기 | 세션 끝에 "spec 체크박스와 결정 로그 갱신해줘" → 다음 세션은 spec만 읽으면 이어짐 |

## 3. 모델·추론 수준
- 구현·테스트 수정: Sonnet (대부분의 코딩)
- ADR, 아키텍처 검토, 꼬인 버그 분석: Opus
- `/model`로 전환, 단순 작업은 `/effort`로 추론 수준 낮추기
- 서브에이전트(`test-runner`)는 haiku로 설정해 둠

## 4. 작업 방식
- **Plan mode 먼저** (Shift+Tab): 여러 파일을 바꾸는 작업은 계획을 승인한 뒤 구현 → 잘못된 방향으로 수백 줄 쓰는 낭비 방지
- **일찍 끊기**: 방향이 틀리면 Esc, 되돌리기는 `/rewind` (또는 Esc 두 번)
- **구체적으로 요청**: "이 코드 개선해줘"(넓게 탐색) 대신 파일·spec·인수 조건을 지정
- **검증 기준 제공**: spec의 인수 조건을 테스트로 먼저 만들게 하면 Claude가 스스로 확인하고 재작업이 줄어든다
- **조금씩 테스트**: 한 계층(마이그레이션 → 서비스 → API) 끝날 때마다 테스트

## 5. 이 프로젝트용 요청 템플릿
```
docs/specs/platform/P-01-core-schema.md 의 "2. 범위" 1번(Flyway 마이그레이션)만 진행해줘.
- 참고: docs/platform/core-schema.md 의 M1 테이블
- 완료 기준: 인수 조건 3번(스키마-딕셔너리 정합성) 테스트 통과
- 다른 범위는 손대지 말고, 끝나면 spec 결정 로그 갱신
```

## 6. 도구 설정
- MCP 서버는 쓰는 것만 켜기 (`/mcp`). GitHub 작업은 MCP보다 `gh` CLI가 컨텍스트를 덜 쓴다.
- Java/TypeScript 코드 인텔리전스 플러그인(언어 서버) 설치 → grep 후 여러 파일 읽기 대신 정의 바로 찾기
- `.claude/settings.json`의 `permissions.deny`로 `node_modules`, `build`, lock 파일, `.env` 읽기 차단 (설정해 둠)
- 테스트 로그가 길면 hook으로 실패만 걸러 보내는 방법도 있다 (공식 문서 예제: PreToolUse hook)

## 7. 정기 점검 (마일스톤마다)
- [ ] 루트 CLAUDE.md 200줄 이하인지, 끝난 마일스톤 관련 지시가 남아 있지 않은지
- [ ] 같은 실수를 두 번 하면 → CLAUDE.md 또는 해당 rules에 한 줄 추가
- [ ] `/memory`로 Claude가 자동 저장한 메모 확인, 틀린 내용 삭제
- [ ] 반복 절차가 생기면 skill로 분리 (항상 로드되지 않음)

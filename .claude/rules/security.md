# 보안 규칙 (항상 적용)

## 공통
- 모든 API는 기본 인증 필요. 공개 엔드포인트는 SecurityConfig의 permitAll 목록으로만 관리.
- 권한 판단은 서버(ACL 엔진). 프론트 숨김은 UX일 뿐이다.
- 비밀번호: Argon2/BCrypt, 로그인 실패 제한·잠금. 로그에 토큰·비밀번호·개인정보·요청 본문 출력 금지.
- CORS는 허용 Origin 목록만, `*` 금지. 에러 응답에 스택트레이스·SQL 노출 금지.
- 의존성 추가 시 취약점 확인 (CI: OWASP Dependency-Check, npm audit, Trivy).

## 멀티테넌시
- 테넌트는 JWT에서만 결정. 요청 파라미터·헤더·스크립트로 테넌트 변경 불가.
  - 예외(ADR-009): 로그인 전에 보여 주는 공개 UI 페이지와 브랜딩의 읽기 전용 API(`/api/v1/public/**`)만 고객 주소로 결정. 공개로 지정한 레코드만 읽고 쓰기·스크립트 실행 금지.
- 커넥션 반환 시 search_path 초기화. 테넌트별 DB 롤 권한으로 다른 스키마 접근 차단.

## 동적 SQL
- 테이블·컬럼 식별자는 딕셔너리 화이트리스트 확인 후 인용. 값은 항상 바인딩. Encoded Query 파서는 허용 연산자만.

## 스크립트 (ADR-003)
- 서버 스크립트: GraalJS 샌드박스, 호스트 접근·파일·네트워크·스레드 차단, 실행 시간 제한. 실행 사용자 권한으로 ACL 적용, 권한 상승 API 금지.
- 클라이언트 스크립트: Web Worker 내부에서만 실행. 메인 스레드 eval 금지.
  - 예외(ADR-009): UI 페이지 스크립트는 `sandbox="allow-scripts"` 프레임에서만 실행. `allow-same-origin` 금지, 토큰 전달 금지, 플랫폼 화면의 CSP 완화 금지.
- 스크립트 편집·백그라운드 실행 권한은 admin/script_admin 한정, 실행 기록 감사.

## 메타데이터·이관
- Update Set Import는 checksum 검증 후에만 Preview. 패키지 안의 스크립트도 Commit 전 구문 검사.
- baseline protected 레코드는 삭제 불가.

## 연계
- 연계 사용자는 UI 로그인 불가. OAuth client secret은 해시 저장.
- Outbound REST: 허용 호스트 목록, 사설 IP·메타데이터 엔드포인트(169.254.169.254 등) 기본 차단.
- 자격증명은 암호화 저장, 스크립트·로그·API 응답에 평문 노출 금지.
- 파일 업로드(첨부·Import): 확장자+MIME+크기 제한, XML은 XXE 비활성화, 압축폭탄 방지.

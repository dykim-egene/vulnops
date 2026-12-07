# 플랫폼 검토와 AWS 배포·도메인 전략

> 작성: 2026-12-07 · 기준: main `2551c5a` (M7.4까지 머지) · 상태: 방향 승인 (2026-12-07)
> 1~3장은 구현된 내용, 4장 이후는 배포·도메인 전략이다. 결정은 ADR-005(2026-12-07 개정)와 ADR-008에 있고, 이 문서와 다르면 ADR을 따른다.
> 도메인은 아직 정해지지 않아 `vulnops.example`로 적는다.

## 0. 요약

- **현재 위치**: M0~M7 완료. 메타데이터만으로 테이블·화면·권한·로직·API를 만들고 다른 환경으로 옮기는 플랫폼이 동작하고, 그 위에서 취약점 앱(`x_vuln`)이 전용 Java 코드 없이 돈다. 다음은 M7.5 다국어와 M7.6 고객 주소이고, AWS는 M10~M11이다.
- **도메인 제안**: 고객마다 운영 `{고객}.vulnops.example`, 개발 `{고객}.dev.vulnops.example`. 인증서는 환경마다 하나면 되고, 서버가 늘어도 주소는 바뀌지 않는다.
- **배치 제안**: 여러 고객이 EC2+RDS 한 벌을 함께 쓰고 데이터는 테넌트(스키마)로 나눈다. 이 한 벌을 **묶음(셀)**이라 부른다. DEV와 PROD를 한 묶음씩으로 시작하고, 고객이 약 20곳을 넘으면 묶음을 추가한다(5.5). 격리가 필요한 고객만 전용 묶음을 쓴다.
- **소스 관리**: 저장소와 이미지는 모든 고객이 하나를 쓴다. 고객별 변경은 소스가 아니라 그 고객의 스키마에 레코드로 저장된다(6.0).
- **ADR-005에서 바꾼 점**: 이전 계획은 main 머지를 DEV에 바로 배포했다. DEV를 고객이 쓰면 검증 전 코드가 고객에게 나간다. 우리 팀만 쓰는 테스트 환경 **INT**(Integration)를 따로 둔다.
- **배포 전 필수 수정**: 현재 코드를 ALB 뒤에 그대로 올리면 클라이언트 IP, Origin 검사, 운영자 API 노출에서 문제가 생긴다(7장).

## 1. 기능별 정리

### 1.1 플랫폼

| 기능 | Spec | 상태 | 하는 일 | 반드시 지켜야 할 규칙 |
|---|---|---|---|---|
| 코어 스키마·기본 레코드 | P-01 | 완료 | 테넌트 생성 한 번으로 DB 롤·스키마·코어 테이블·기본 레코드·admin까지 구성 | 기본 레코드는 SQL이 아닌 JSON 패키지. 테넌트가 고친 기본 레코드는 업그레이드가 덮어쓰지 않음 |
| 테이블·딕셔너리 | P-02, ADR-006 | 구현됨 | 화면이나 API로 테이블·필드를 만들면 즉시 DDL 실행. 상속, Choice, Reference, 자동번호 | 상속은 테이블별 분리 + JOIN, 깊이 5까지. 컬럼은 바로 DROP하지 않고 비활성 처리 |
| 레코드 엔진·Table API | P-03 | 구현됨 | 모든 테이블의 CRUD, Encoded Query, 낙관적 락 | 모든 읽기·쓰기가 `RecordService` 하나를 지남. 연산자와 식별자는 허용 목록만 |
| 인증·사용자·Role | P-04 | 구현됨 | 로그인, 토큰 회전, 그룹·Role 상속, 권한 상승(elevate), 대리 로그인(impersonate) | Access token 15분(메모리 보관), refresh 8시간(httpOnly 쿠키). Role은 토큰에 넣지 않음 |
| ACL | P-05 | 완료 | 테이블·필드·조건·스크립트 단위 권한 | 규칙이 없으면 거부. 레코드와 필드 ACL을 모두 통과해야 함. 단건 읽기 거부는 404 |
| 스크립트 엔진 | P-06, ADR-003 | 완료 | Business Rule(before·after·query), Script Include, 시스템 속성, 백그라운드 스크립트 | 호스트·파일·네트워크·스레드 차단, 동기 실행 5초 제한, 실행 사용자 권한으로 동작. async BR은 M8 |
| Update Set·패키지 | P-07, ADR-004 | 완료 | 메타데이터 변경 자동 캡처, 내보내기·가져오기·Preview·Commit·Back out, 원격 가져오기 | 캡처는 저장과 같은 트랜잭션. 체크섬 불일치면 Commit 불가. 업무 데이터는 옮기지 않음 |
| 폼·화면 동작 | P-08, ADR-002 | 완료 | 범용 폼, 폼 디자이너, UI Policy, Client Script, 리치 텍스트, 관리 화면 | 레이아웃은 JSON, 스크립트는 별도 레코드. Client Script는 Web Worker 안에서만 실행 |
| 리스트·메뉴·셸 | P-09 | 완료 | 범용 리스트, 필터, 메뉴, 즐겨찾기, 히스토리, 전역 검색 | 메뉴도 레코드이며 표시 여부는 서버가 Role로 판단 |
| 연계(REST) | P-10 | 완료 | Scripted REST, OAuth, 외부 호출, Explorer, OpenAPI 생성 (1.2) | 연계 토큰은 정해진 API 경로에만 접근 |
| 감사 | P-11 §A | 완료 | 필드 단위 변경 이력, 삭제 스냅샷, 권한 상승·대리 로그인 기록 | `sys_audit`은 시스템 권한으로도 수정·삭제 불가. Journal·첨부는 M8 |
| 다국어 | P-19 | 초안 | 기본 영어 + 한국어 언어팩 | M7.5에서 구현 예정 |

아직 없는 기능: 이벤트·알림·예약 작업(P-12), 워크플로우·승인(P-13), Import Set(P-14), 포털(P-15), SLA(P-16), 로그·진단(P-17), 앱 설치 관리(P-18).

### 1.2 M7 연계 기능

| 단계 | 내용 | 핵심 보안 결정 |
|---|---|---|
| M7.1 Scripted REST | `/api/v1/x/{scope}/{api_id}`에 스크립트로 API 정의 | operation Role과 endpoint ACL을 모두 검사 |
| M7.2 OAuth | Client Credentials, 호출 로그, 호출량 제한 | `client_id` 앞부분이 테넌트. 연계 사용자는 화면 로그인 불가. secret은 해시로 저장 |
| M7.3 외부 호출 | REST 메시지, 자격증명, 원격 Update Set 가져오기 | 허용 호스트가 비면 전부 차단. 사설 IP는 허용 목록에 있어도 차단. 자격증명은 AES-GCM 암호화 |
| M7.4 Explorer | API 시험 화면, 테스트 컬렉션, OpenAPI 3.1 | 서버가 자기 자신을 호출해 실제와 같은 필터를 탐. 연계 사용자로 실행하려면 `admin`과 활성화된 `security_admin` 필요 |

### 1.3 취약점 관리 앱 (A-01, `x_vuln` 1.1.0)

- 테이블은 자산, CVE, 취약점(`task` 상속) 세 개다. 발견 → 조치 → 검증 → 종료, 그리고 위험 수용과 재오픈을 상태 전이 규칙으로 관리한다.
- CVSS 점수로 심각도를 정하고, 심각도로 조치 기한을 계산한다(CRITICAL 7일, HIGH 30일, MEDIUM 90일, LOW 180일).
- Role은 viewer, analyst, admin이다. analyst는 자기에게 할당된 건의 상태만 바꿀 수 있다.
- 설치는 JSON 패키지를 Update Set으로 가져와 Commit한다. 클릭 설치는 M12(P-18)에서 만든다.

### 1.4 검토에서 확인한 빈틈

| 항목 | 내용 |
|---|---|
| OAuth로 취약점 CRUD | M7 인수 조건을 완료로 표시했지만, 근거인 `OAuthTests`는 일반 테이블로 확인한 것이다. `x_vuln` 테이블을 OAuth 토큰으로 CRUD하는 테스트를 추가하는 편이 좋다 |
| 버전 태그 | 마일스톤마다 태그를 붙이기로 했는데 마지막 태그가 `v0.4.0`이다. M5~M7의 태그가 없다 |
| 플랫폼 버전 검사 | ADR-005의 `requiresPlatform`이 서버 코드에 없다. DEV와 PROD 버전이 다를 때 필요하다(6.3) |
| 저장소 공개 여부 | ADR-005는 이미지를 Private로 적었지만 저장소는 현재 Public이다. 상용화 전에 저장소와 GHCR 패키지의 공개 범위를 정해야 한다 |
| 의존성 점검 | 서버용 OWASP Dependency-Check가 CI에 TODO로 남아 있다. 이미지 Trivy 스캔과 npm audit은 동작한다 |

## 2. 주요 라이브러리

| 영역 | 라이브러리 | 쓰는 곳과 이유 |
|---|---|---|
| 서버 기반 | Java 21, Spring Boot 4.1.3 | 가상 스레드 사용 |
| DB 접근 | Spring JDBC(`JdbcClient`), Flyway, PostgreSQL 16 | 런타임에 테이블이 생기므로 JPA를 쓰지 않음. Flyway는 코어 테이블만 |
| 인증 | Spring Security OAuth2 Resource Server(Nimbus), BouncyCastle 1.87 | JWT RS256 서명·검증, Argon2 비밀번호 해시 |
| 서버 스크립트 | GraalJS Community 25.0.5 | 샌드박스 JavaScript 실행 |
| HTML 정제 | jsoup 1.24.1(서버), DOMPurify 3.5.1(클라이언트) | 저장할 때와 보여 줄 때 각각 XSS 차단 |
| 외부 호출 | Apache HttpClient 5 | 검사한 IP에만 연결하도록 DNS 해석을 직접 제어(SSRF 방어) |
| 화면 기반 | React 19.3, TypeScript 6.0, Vite 8, React Router 8 | SPA |
| 서버 상태 | TanStack Query 5 | API 데이터 캐시와 갱신 |
| 편집기 | Monaco 0.57, Tiptap 3, dnd-kit | 스크립트·JSON 편집, 리치 텍스트, 폼 디자이너 |
| 테스트 | JUnit 5, Testcontainers, Vitest 5, MSW 3, Playwright 1.65 | 서버는 실제 PostgreSQL로, Client Script 격리는 실제 Chromium으로 검증 |
| 품질·배포 | Spotless, ESLint, Trivy, GitHub Actions, GHCR | PR마다 포맷·테스트·이미지 스캔 |

## 3. 시스템 아키텍처 (현재)

### 3.1 전체 구조

```mermaid
flowchart TB
  user["사용자 브라우저<br/>React SPA"]
  worker["Client Script<br/>Web Worker 샌드박스"]
  ext["외부 시스템<br/>OAuth 연계"]

  subgraph web["client 컨테이너"]
    nginx["nginx<br/>정적 파일 · CSP · 프록시"]
  end

  subgraph app["server 컨테이너 · Spring Boot"]
    sec["보안 필터<br/>JWT · 연계 경로 제한 · 호출량 제한"]
    api["API<br/>Table · Scripted REST · UI 번들 · Update Set"]
    engine["레코드 엔진<br/>RecordService"]
    acl["ACL 엔진"]
    script["스크립트 엔진<br/>GraalJS 샌드박스"]
    pkg["패키지 · Update Set 엔진"]
    out["외부 호출<br/>허용 호스트 · IP 검사"]
    tenant["테넌트 관리<br/>생성 · 업그레이드"]
  end

  subgraph db["PostgreSQL 16"]
    plat[("platform 스키마<br/>테넌트 목록 · 운영자")]
    t1[("t_acme 스키마")]
    t2[("t_globex 스키마")]
  end

  target["외부 API · 다른 환경"]

  user --> nginx
  user -.- worker
  ext --> nginx
  nginx --> sec --> api --> engine
  engine --> acl
  engine <--> script
  api --> pkg --> engine
  api --> tenant --> plat
  script --> out
  pkg --> out
  out --> target
  engine --> t1
  engine --> t2
```

### 3.2 저장 한 번에 일어나는 일

화면, REST, 스크립트가 모두 이 경로로 저장한다. 규칙을 한 곳에만 두면 되는 이유다. 패키지 설치도 같은 엔진을 쓰지만 시스템 권한으로 실행되어 ACL 검사와 캡처는 하지 않는다.

```mermaid
flowchart LR
  a["ACL 검사"] --> b["BR before"] --> c["딕셔너리 검증"] --> d["저장<br/>필요하면 DDL"] --> e["감사 기록"] --> f["Update Set 캡처"] --> g["BR after"] --> h["커밋<br/>캐시 무효화"]
```

### 3.3 배포에 영향을 주는 구조적 특징

| 특징 | 배포에 주는 의미 |
|---|---|
| 테넌트마다 스키마와 DB 롤(`t_{key}`)이 따로 있음 | 여러 고객을 한 RDS에 둘 수 있다. 롤은 DB 인스턴스 전체에서 공유되므로 **DEV와 PROD는 RDS 인스턴스를 나눠야 한다**. 데이터베이스만 나누면 같은 고객의 롤이 겹친다 |
| 딕셔너리·ACL·스크립트 캐시와 호출량 제한이 서버 메모리에 있음 | 지금은 **묶음마다 서버 1대만** 가능하다. 2대면 한쪽에서 바꾼 권한이 다른 쪽에 반영되지 않는다 |
| 서버가 뜰 때 모든 테넌트를 차례로 업그레이드 | 고객이 늘수록 배포 시간이 길어지고, 한 테넌트가 실패하면 서버 전체가 뜨지 않는다 |
| 화면과 API가 같은 주소를 쓴다(CSP `connect-src 'self'`) | `api.` 도메인을 따로 만들지 않는다 |
| CI가 기본 러너에서 x86 이미지만 빌드 | EC2는 x86 계열을 고른다. Graviton을 쓰려면 멀티 아키텍처 빌드가 필요하다 |

## 4. 도메인 전략

### 4.1 전제

"하나의 서비스당 dev와 prod 인스턴스"를 **고객이 서비스를 하나 구독하면 개발 인스턴스와 운영 인스턴스를 하나씩 받는 것**으로 해석했다. 고객은 개발 인스턴스에서 테이블·화면·스크립트를 만들고 Update Set으로 운영에 옮긴다.

여기서 인스턴스는 고객이 보는 단위, 즉 주소 하나와 데이터 한 벌이다. 물리 서버를 고객마다 둘지는 5장에서 따로 정한다.

### 4.2 주소 체계

| 용도 | 주소 | 예 |
|---|---|---|
| 고객 운영 | `{고객}.vulnops.example` | `acme.vulnops.example` |
| 고객 개발 | `{고객}.dev.vulnops.example` | `acme.dev.vulnops.example` |
| 내부 검증 | `{테넌트}.int.vulnops.example` | `demo.int.vulnops.example` |
| 운영자 API | `ops-{묶음}.{환경 도메인}` (사내에서만 접근) | `ops-p1.vulnops.example`, `ops-d1.dev.vulnops.example` |
| 제품 소개 | `www.vulnops.example`, `vulnops.example` | 앱과 분리된 정적 사이트 |

테넌트 목록이 묶음마다 따로 있으므로 운영자 API 주소도 묶음마다 하나다. 고객 이름에는 `-`를 쓸 수 없어 겹치지 않는다(4.5).

화면, REST, OAuth 토큰 발급은 모두 고객 주소 하나를 쓴다. 예를 들어 연계 시스템은 `https://acme.vulnops.example/oauth/token`과 `/api/v1/table/...`을 호출한다.

### 4.3 이 방식을 고른 이유

| 방식 | 장점 | 단점 | 판단 |
|---|---|---|---|
| **`acme.dev.vulnops.example`** | DEV 전체를 와일드카드 레코드 하나와 인증서 하나로 처리. DEV 영역을 별도 AWS 계정에 위임 가능 | 인증서가 환경마다 필요 | **권장** |
| `acme-dev.vulnops.example` | 주소가 한 단계 짧음 | 운영과 같은 와일드카드에 걸려 고객마다 DEV 레코드가 필요. `foo-dev`라는 고객 이름과 충돌 | 제외 |
| `vulnops.example/acme` | 인증서와 DNS가 하나 | 모든 고객이 같은 출처를 공유해 쿠키·브라우저 격리가 사라짐 | 제외 |
| DEV용 도메인을 따로 구매 | 브라우저 기준으로도 DEV와 PROD가 완전히 다른 사이트 | 도메인 관리가 두 배 | 격리 요구가 강하면 대안 |

ACM 와일드카드 인증서는 한 단계만 덮으므로(`*.vulnops.example`은 `acme.dev.vulnops.example`에 적용되지 않음) 환경마다 하나씩 발급한다.

### 4.4 DNS와 인증서

| 영역 | 위치 | 레코드 | 인증서(ACM, DNS 검증) |
|---|---|---|---|
| `vulnops.example` | PROD 계정 Route 53 | `*` → PROD-1 ALB, 다른 묶음의 고객과 `ops-*`는 개별 레코드, `www`·apex → 소개 사이트, `dev`·`int` → NS 위임 | `*.vulnops.example` |
| `dev.vulnops.example` | 비운영 계정 | `*` → DEV-1 ALB, 다른 묶음의 고객과 `ops-*`는 개별 레코드 | `*.dev.vulnops.example` |
| `int.vulnops.example` | 비운영 계정 | `*` → INT ALB | `*.int.vulnops.example` |

- 첫 묶음(PROD-1, DEV-1)의 고객은 테넌트만 만들면 된다. 다른 묶음이나 전용 묶음의 고객은 그 묶음의 ALB를 가리키는 개별 레코드를 추가한다. 개별 레코드는 와일드카드보다 우선한다.
- 묶음마다 ALB를 하나씩 두고, 같은 계정·리전의 ALB는 환경의 와일드카드 인증서를 함께 쓴다.
- **같은 도메인의 Private Hosted Zone을 만들지 않는다.** PROD가 DEV에서 Update Set을 가져올 때 사설 IP로 해석되면 SSRF 방어가 연결을 막는다. 공인 주소로 HTTPS 접속해야 한다.
- 고객 자체 도메인(`itsm.acme.com`)은 처음에는 제공하지 않는다. 고객마다 인증서를 관리해야 하고 ALB 기본 한도가 인증서 25개다(증설 신청 가능).

### 4.5 주소와 테넌트 연결

지금은 로그인 화면에서 사용자가 테넌트를 직접 입력한다. 기본값(`VITE_DEFAULT_TENANT`)은 빌드할 때 고정되므로, 이미지 하나를 여러 환경에 쓰는 원칙과 맞지 않는다. 다음과 같이 바꾼다.

1. 서버 설정에 환경 도메인(`vulnops.example` 또는 `dev.vulnops.example`)을 둔다. 요청 Host에서 그 부분을 떼면 고객 이름이다.
2. 로그인 화면은 고객 이름을 주소에서 얻고 입력란을 숨긴다. 이 단계에서 DB를 조회하지 않으므로 어떤 고객이 있는지 드러나지 않는다.
3. 로그인, refresh, OAuth 토큰 발급, API 호출에서 **주소의 고객과 요청·토큰의 테넌트가 다르면 거부**한다.
4. 데이터를 읽을 테넌트는 지금처럼 JWT로만 정한다. Host는 검사에만 쓰고 테넌트를 바꾸는 데 쓰지 않는다.

이름 규칙도 필요하다.

- 테넌트 키는 `_`를 허용하지만 호스트 이름에는 쓸 수 없다. 새 테넌트는 영문 소문자와 숫자만 허용한다(`^[a-z][a-z0-9]{1,29}$`).
- 예약어 `dev`, `int`, `ops`, `www`, `api`, `admin`, `status`, `mail`, `auth` 등은 고객 이름으로 쓸 수 없다.
- 한 고객의 테넌트 키는 DEV와 PROD에서 같게 한다.

### 4.6 DEV와 PROD를 섞이지 않게 하는 장치

| 장치 | 내용 |
|---|---|
| 서명 키 | `VULNOPS_JWT_PRIVATE_KEY`를 환경마다, 같은 환경에서도 묶음마다 다르게 만든다. 발급자 값(`vulnops`)과 테넌트 키가 모든 환경에서 같으므로, 키를 공유하면 DEV 토큰이 PROD의 서명·발급자 검사를 통과하고 세션·사용자 조회만 방어선으로 남는다 |
| 암호화 키 | `VULNOPS_CREDENTIAL_MASTER_KEY`도 환경·묶음마다 다르게 만든다. DEV 키로 PROD 자격증명을 풀 수 없어야 한다 |
| 쿠키 | 지금처럼 `Domain`을 지정하지 않는다. 발급한 주소에만 전송된다 |
| 화면 표시 | DEV 화면에 색 띠와 `DEV` 표시를 넣는다. 현재 화면에는 환경 구분이 없다 |

## 5. AWS 배치

### 5.1 공용과 전용

| | 공용 묶음 (권장 기본) | 전용 묶음 |
|---|---|---|
| 구성 | 여러 고객이 EC2+RDS 한 벌을 공유, 고객은 스키마로 분리 | 고객마다 DEV와 PROD 각각 EC2+RDS |
| 비용 | 고객이 늘어도 천천히 증가 | 고객 수에 비례 |
| 격리 | DB 롤·스키마 수준. CPU·메모리는 공유 | 서버와 DB까지 분리 |
| 배포 | 묶음당 한 번. 같은 묶음의 고객은 동시에 업그레이드 | 고객 수만큼 반복. 버전을 고객별로 조절 가능 |
| 복구 | RDS를 새 인스턴스로 복원한 뒤 해당 스키마만 옮김 | 그 고객의 RDS만 복원 |
| 맞는 고객 | 대부분 | 규제·계약상 격리가 필요하거나 부하가 큰 고객 |

공용으로 시작하고 전용은 상위 요금제로 둔다. 현재 GraalJS 구성에는 스크립트별 메모리 상한이 없어, 한 고객의 잘못된 스크립트가 같은 묶음의 다른 고객에게 영향을 줄 수 있다. 공용 PROD를 열기 전에 ADR-003이 미뤄 둔 ISOLATED 전환 여부를 결정해야 한다.

고객사가 3곳(acme, globex, initech)이면 공용 방식은 다음과 같다. 고객용 서버는 EC2 2대와 RDS 2개이고, 내부용 INT 한 벌이 따로 있다. 전용 방식이라면 고객용만 EC2 6대와 RDS 6개가 된다.

```mermaid
flowchart LR
  subgraph addrd["고객 개발 주소"]
    ad["acme.dev.vulnops.example"]
    gd["globex.dev.vulnops.example"]
    id["initech.dev.vulnops.example"]
  end
  subgraph addrp["고객 운영 주소"]
    ap["acme.vulnops.example"]
    gp["globex.vulnops.example"]
    ip["initech.vulnops.example"]
  end
  de["DEV-1 EC2"]
  pe["PROD-1 EC2"]
  dr[("DEV-1 RDS<br/>t_acme · t_globex · t_initech")]
  pr[("PROD-1 RDS<br/>t_acme · t_globex · t_initech")]
  ad --> de
  gd --> de
  id --> de
  de --> dr
  ap --> pe
  gp --> pe
  ip --> pe
  pe --> pr
```

### 5.2 AWS 구성도

PROD와 DEV가 한 묶음씩인 시작 시점의 구성이다.

```mermaid
flowchart TB
  u["고객 사용자 · 연계 시스템"]
  dns["Route 53<br/>*.vulnops.example<br/>*.dev.vulnops.example"]
  gh["GitHub Actions<br/>OIDC + SSM Run Command"]
  ghcr["GHCR<br/>서버 · 클라이언트 이미지"]

  subgraph prod["PROD 계정"]
    palb["ALB + ACM<br/>인터넷에 443 공개"]
    subgraph pvpc["PROD private subnet"]
      pec2["EC2 Rocky Linux<br/>nginx + server"]
      prds[("RDS PostgreSQL 16<br/>Multi-AZ · PITR")]
    end
    pnat["NAT Gateway<br/>고정 IP"]
    psec["Secrets Manager<br/>CloudWatch"]
  end

  subgraph non["비운영 계정"]
    dalb["DEV ALB + ACM"]
    subgraph dvpc["DEV private subnet"]
      dec2["고객 DEV EC2<br/>nginx + server"]
      drds[("고객 DEV RDS")]
    end
    int["INT 스택<br/>같은 구성 · 작은 크기"]
  end

  u --> dns
  dns --> palb --> pec2 --> prds
  dns --> dalb --> dec2 --> drds
  pec2 --> psec
  pec2 --> pnat
  pnat -->|"Update Set 가져오기"| dalb
  gh --> pec2
  gh --> dec2
  gh --> int
  ghcr --> pec2
  ghcr --> dec2
  ghcr --> int
```

DEV와 INT에도 NAT Gateway, Secrets Manager, CloudWatch가 있다. 그림에서는 줄였다.

### 5.3 환경별 구성

INT는 우리 팀이 새 플랫폼 버전을 확인하는 곳이고, DEV는 고객이 자기 화면·필드·스크립트를 만드는 곳이다. EC2와 RDS는 묶음 하나 기준이다.

| 항목 | INT (내부) | DEV (고객 개발) | PROD (고객 운영) |
|---|---|---|---|
| 사용자 | 우리 팀 | 고객 관리자·개발자 | 고객 전체 사용자 |
| EC2 | 1대, 업무 시간만 가동 가능 | 1대 | 1대 (늘리려면 5.4 필요) |
| RDS | Single-AZ, 백업 짧게 | Single-AZ, 자동 백업 | Multi-AZ, PITR, 삭제 방지 |
| 접근 | 사내 IP만 | 인터넷 | 인터넷, WAF 검토 |
| 백그라운드 스크립트 | 켬 | 켬 | 끔 (`vulnops.script.background-enabled=false`) |
| ACL 디버그 API | 켬 | 끔 | 끔 |
| 외부 호출의 사설망·http 허용 | 끔 | 끔 | 끔 |

공통 사항:

- EC2 보안 그룹은 ALB에서 오는 nginx 포트(8080)만 받고, RDS는 EC2에서 오는 5432만 받는다. server 컨테이너 포트는 외부에 열지 않는다. 22번 포트도 열지 않고 SSM Session Manager로 접속한다.
- 비밀값은 Secrets Manager에 묶음별로 둔다: DB 접속 정보, JWT 키, 자격증명 마스터 키, 최초 운영자 비밀번호.
- 앱의 DB 계정은 RDS 마스터 계정이 아니라, 테넌트 롤과 스키마를 만들 권한(`CREATEROLE`, 해당 DB의 `CREATE`)만 가진 별도 계정으로 한다. INT에서 테넌트 생성까지 확인한다.
- 헬스체크는 `/actuator/health/readiness`를 쓴다. `/healthz`는 nginx만 확인하므로 서버 장애를 잡지 못한다.
- 컨테이너 로그는 CloudWatch Logs로 보낸다.

### 5.4 가용성의 한계

서버가 묶음마다 1대라 배포할 때 짧은 중단이 있고, EC2 장애 때는 복구될 때까지 멈춘다. RDS Multi-AZ는 DB만 보호한다. 점검 시간을 공지하고 시작하되, 무중단을 약속하려면 다음이 먼저 필요하다.

1. 캐시 무효화를 서버끼리 전달 (예: PostgreSQL `LISTEN/NOTIFY`)
2. 호출량 제한을 공유 저장소로 이동
3. 테넌트 업그레이드를 서버 기동과 분리

### 5.5 고객 100곳으로 확장

고객사마다 사용자가 500명이라고 가정한 추정이다. **부하 테스트는 아직 하지 않았다.**

| 항목 | 가정 | 고객 100곳 | 묶음 하나(20곳) |
|---|---|---|---|
| 전체 사용자 | 고객당 500명 | 50,000명 | 10,000명 |
| 동시 사용자 | 5~10% | 2,500~5,000명 | 500~1,000명 |
| 평상시 요청 | 1인당 20~30초에 1회 | 초당 약 80~250건 | 초당 약 17~50건 |
| 피크 요청 | 평상시의 3배 | 초당 약 250~750건 | 초당 약 50~150건 |

100곳을 한 묶음에 넣지 않는 이유:

| 문제 | 100곳을 한 묶음에 둘 때 |
|---|---|
| 서버를 늘릴 수 없음 (5.4) | 더 큰 서버로 바꾸는 방법뿐 |
| DB 연결 수를 설정하지 않아 HikariCP 기본값 10개 | 요청당 50ms를 점유하면 초당 약 200건이 한계. 설정으로 늘릴 수 있음 |
| 스크립트가 자원을 공유 (동기 실행 최대 5초, 메모리 상한 없음) | 한 고객의 느린 스크립트가 모든 고객에게 영향 |
| 기동할 때 테넌트를 차례로 업그레이드 | 한 곳에 5초라고 가정하면 약 8분 동안 전체 중단 |
| 장애 범위 | 서버 한 대가 멈추면 50,000명 모두 중단 |

그래서 묶음을 나눈다. 20곳은 출발점이며 실제 크기는 부하 테스트로 정한다.

```mermaid
flowchart LR
  dns["Route 53<br/>{고객}.vulnops.example"]
  dns --> p1["PROD-1<br/>EC2 + RDS<br/>고객 1~20"]
  dns --> p2["PROD-2<br/>EC2 + RDS<br/>고객 21~40"]
  dns --> p3["PROD-3<br/>EC2 + RDS<br/>고객 41~60"]
  dns --> p4["PROD-4<br/>EC2 + RDS<br/>고객 61~80"]
  dns --> p5["PROD-5<br/>EC2 + RDS<br/>고객 81~100"]
```

DEV는 사용자가 적어 2~3묶음으로 시작할 수 있다고 본다. 그러면 고객용 EC2는 7~8대다. 모든 고객을 전용으로 두면 200대가 된다.

| 고객사 | 구성 | 먼저 할 일 |
|---|---|---|
| 1~20곳 | PROD 1묶음, DEV 1묶음 | DB 연결 수 조정, 7.2의 6·7번, 부하 테스트 |
| 20~100곳 | PROD 2~5묶음, DEV 2~3묶음 | 고객 배정 대장, 묶음별 순차 배포, 개통 자동화 |
| 100곳 이상 또는 무중단 필요 | 묶음 추가, 묶음마다 서버 2대 이상 | 5.4의 세 가지 |

처음부터 여러 묶음을 만들지는 않는다. 다만 다음은 첫 묶음부터 지킨다.

- 인프라 정의와 배포 작업은 묶음 이름을 입력으로 받는다. 묶음 추가가 코드 복사가 되지 않게 한다.
- **고객 배정 대장**(고객 이름, DEV 묶음, PROD 묶음)을 한 곳에서 관리한다. 테넌트 목록은 묶음마다 따로 있어, 다른 묶음에 같은 이름이 있는지 서버가 알 수 없다.
- 고객을 다른 묶음으로 옮기는 기능은 아직 없다. 스키마와 DB 롤을 옮기고, 마스터 키가 다르므로 저장된 자격증명을 다시 암호화하고, DNS를 바꿔야 한다. 큰 고객은 처음부터 여유 있는 묶음에 배정한다.

## 6. 릴리스와 배포

### 6.0 소스와 고객별 변경

저장소는 하나이고 고객별 브랜치나 소스 복사본을 만들지 않는다. 서버에는 소스가 아니라 빌드된 이미지만 올라간다.

| | 플랫폼 소스 | 고객별 변경 |
|---|---|---|
| 예 | Java, React, 기본 레코드 | 고객이 추가한 필드·화면·스크립트 |
| 저장 위치 | GitHub (모든 고객 공통) | 그 고객의 DB 스키마 |
| 변경하는 쪽 | 우리 | 고객 |
| DEV → PROD | 새 이미지 배포 (6.1) | Update Set (6.3) |

- 업그레이드는 고객이 수정한 기본 레코드를 덮어쓰지 않는다. 대신 그 레코드에는 우리의 새 수정도 자동으로 들어가지 않는다.
- 취약점 앱(`x_vuln`)은 플랫폼과 함께 올라가지 않는다. 지금은 고객별로 새 패키지를 Import하고, 설치·업그레이드 관리는 M12에서 만든다.

### 6.1 흐름

```mermaid
flowchart LR
  pr["PR<br/>테스트 · 스캔"] --> main["main 머지<br/>sha 이미지 빌드"]
  main --> i["INT<br/>자동 배포"]
  i --> tag["vX.Y.Z 태그<br/>같은 이미지 재태깅"]
  tag --> d["고객 DEV<br/>배포"]
  d --> soak["관찰 기간"]
  soak --> ok{"승인"}
  ok --> p["PROD-1<br/>배포 · 확인"]
  p --> rest["나머지 PROD 묶음<br/>차례로 배포"]
```

| | ADR-005 개정 전 | 개정 후 |
|---|---|---|
| main 머지 | DEV 자동 배포 | **INT** 자동 배포 |
| `vX.Y.Z` 태그 | 승인 후 PROD | 고객 DEV → 관찰 기간(예: 1주) → 승인 → PROD-1 → 나머지 묶음 |

묶음이 하나일 때는 PROD-1에서 끝난다. 긴급 패치(`v1.3.1` 등)도 같은 순서로 배포하되 관찰 기간을 줄인다. PROD 묶음끼리 버전이 다른 기간은 짧게 유지한다.

한 번 빌드한 이미지를 끝까지 쓰는 원칙, GitHub OIDC와 SSM 배포, 실패 시 자동 롤백은 ADR-005 그대로다.

### 6.2 묶음 하나를 배포하는 순서

1. RDS 스냅샷 생성 (DEV·PROD)
2. SSM으로 인스턴스에서 배포 스크립트 실행: 비밀값 조회 → 새 태그 pull → 컨테이너 교체
3. 서버가 기동하며 플랫폼 스키마와 그 묶음의 모든 테넌트를 업그레이드
4. readiness와 스모크 테스트(로그인, Table API 조회) 확인
5. 실패하면 직전 태그로 되돌림. DB는 되돌리지 않으며, 그래서 한 릴리스 안에서 컬럼을 지우거나 이름을 바꾸지 않는다

새 스키마와 기본 레코드가 적용된 DB에서 이전 이미지가 정상 기동하는지는 아직 확인하지 않았다. INT에서 롤백 연습을 한 뒤 PROD를 연다.

### 6.3 고객의 변경을 DEV에서 PROD로

플랫폼 배포(우리가 함)와 메타데이터 이관(고객이 함)은 별개다.

1. 고객이 DEV에서 작업하고 Update Set을 완료한다.
2. PROD의 원격 인스턴스에 `https://acme.dev.vulnops.example`을 등록하고 목록에서 가져온다. 항상 PROD가 DEV에서 당겨 오며, DEV에는 PROD 자격증명을 두지 않는다.
3. PROD에서 Preview로 충돌을 확인하고 Commit한다. 문제가 있으면 Back out한다.

고객을 개통할 때 준비할 것:

- DEV: `update_set_source` Role만 가진 연계 사용자와 OAuth client. 허용 IP는 PROD의 NAT 고정 IP(7.1의 1번 수정 후 동작)
- PROD: 위 client의 자격증명(허용 호스트는 DEV 주소), 외부 호출 허용 호스트에 DEV 주소 추가

관찰 기간에는 DEV가 PROD보다 새 버전이다. 새 버전 기능을 쓴 Update Set이 이전 버전 PROD로 가면 깨질 수 있으므로 `requiresPlatform` 검사를 구현하거나, 그동안 이관을 막아야 한다.

### 6.4 고객 개통 절차

1. 고객 이름 확정(예약어 확인, 배정 대장에서 모든 묶음의 중복 확인)
2. DEV·PROD 묶음을 배정하고 대장에 기록. 첫 묶음이 아니면 DNS 레코드 추가
3. 배정한 두 묶음에 같은 테넌트 키로 테넌트 생성 (`POST /api/platform/tenants`)
4. 앱 설치: 지금은 패키지 Import, M12 이후 앱 카탈로그
5. 6.3의 이관 연결 구성
6. 두 주소로 로그인 확인 후 관리자 계정 전달

처음 몇 고객은 수동으로 하고 이후 스크립트로 묶는다. 고객 해지 때의 데이터 반출·삭제 절차와 PROD 데이터를 DEV로 복제하는 기능은 아직 없다.

## 7. AWS에 올리기 전에 고쳐야 할 것

현재 코드를 읽고 확인한 항목이다. AWS에서 재현한 것은 아니다.

### 7.1 필수: 고치지 않으면 서비스가 깨지거나 노출된다

| # | 문제 | 근거 | 조치 |
|---|---|---|---|
| 1 | **모든 사용자가 같은 IP로 보인다.** 로그인 제한(IP+테넌트별 분당 20회)을 고객사 전체가 나눠 쓰고, 토큰 발급 제한(IP당 분당 120회)은 전 고객이 나눠 쓴다. OAuth 허용 IP도 동작하지 않는다 | `ClientInfo`가 `getRemoteAddr()`만 사용. ALB와 nginx 뒤에서는 nginx 주소가 된다 | 신뢰하는 프록시(ALB, nginx)가 붙인 `X-Forwarded-For`만 해석. 클라이언트가 보낸 값은 믿지 않음 |
| 2 | **고객을 추가할 때마다 서버 설정 변경과 재시작이 필요하다.** 목록에 없는 주소에서는 refresh가 403이 되어 새로고침 때 로그인이 풀린다 | `AuthController.checkOrigin`과 CORS가 `VULNOPS_CORS_ALLOWED_ORIGINS` 정확 일치만 허용 | Origin이 요청 주소와 같은지 비교. 환경 도메인 밖의 Host는 거부 |
| 3 | 서버가 HTTPS 요청을 HTTP로 인식한다. 2번의 같은 주소 비교도 어긋난다 | nginx가 `X-Forwarded-Proto`를 `$scheme`(http)으로 덮어씀. 서버에 전달 헤더 설정도 없음 | ALB가 보낸 값을 전달하고 서버에서 신뢰 프록시 설정 |
| 4 | **운영자 API가 모든 고객 주소에 노출된다.** 테넌트를 만드는 운영자의 로그인 API가 인터넷에 열린다 | nginx가 `/api/` 전체를 서버로 전달하고 `/api/platform/auth/login`은 공개 경로 | 고객 주소에서는 `/api/platform/`을 404로 처리하고 `ops-{묶음}` 주소에서만, 사내 IP로 제한 |
| 5 | 주소와 테넌트가 연결되어 있지 않다 | 4.5 | Host 검사와 로그인 화면 변경. Explorer는 서버가 `127.0.0.1`로 자기를 호출하므로 이 경로를 따로 처리 |

### 7.2 공용 PROD를 열기 전

| # | 문제 | 조치 |
|---|---|---|
| 6 | 한 테넌트의 업그레이드 실패가 서버 기동을 막아 같은 묶음의 전 고객이 중단된다 (`TenantStartupRunner`) | 실패한 테넌트만 중지 상태로 두고 나머지는 기동. 실패 알림 |
| 7 | 스크립트 메모리 상한이 없다 | ADR-003의 ISOLATED 전환 여부 결정 |
| 8 | DEV와 PROD 버전 차이를 검사하지 않는다 | `requiresPlatform` 구현 |
| 9 | 호출 로그·감사·테스트 결과가 계속 쌓인다. 보존 기간 삭제는 P-12 몫 | 로드맵대로 M8을 먼저 끝내면 해결. 순서를 바꾸면 임시 정리 작업 필요 |
| 10 | 화면에 DEV/PROD 구분이 없다 | 환경 표시 추가 |
| 11 | DB 연결 수가 기본값 10개다 | 부하 테스트로 값을 정하고 RDS 최대 연결 수와 맞춤 |
| 12 | 묶음 하나의 수용량을 모른다 | 고객 20곳·사용자 10,000명 기준 부하 테스트. 테넌트 20곳의 업그레이드 시간도 측정 |

## 8. 진행 순서

| 단계 | 내용 | 완료 기준 |
|---|---|---|
| 1. 결정 | ADR-005 개정, ADR-008 작성(완료). 9장의 남은 질문 결정 | ADR-008 승인 (2026-12-07 완료) |
| 2. M7.6·M10 코드 준비 | 7.1의 5번은 M7.6(M8 전), 1~4번은 M10. 로컬에서 프록시를 앞에 두고 검증 가능 | 프록시 뒤에서 IP·Origin·Host 검사 테스트 통과 |
| 3. M10 환경 | 비운영 계정, INT 스택, SSM 자동 배포, 롤백 연습 | main 머지가 INT에 자동 반영, 실패 시 자동 복구 |
| 4. M11 | 7.2 처리, DEV-1과 PROD-1 묶음, 승인 배포, 복원 연습, 부하 테스트 | 시험 고객 하나로 DEV → PROD 이관과 배포·복원 성공. **고객 20곳·사용자 10,000명 부하(피크 초당 150건) 테스트 통과** |
| 5. 첫 고객 | 6.4 절차로 개통 | 고객이 두 주소를 사용 |
| 6. 확장 | 부하 테스트로 정한 크기에 가까워지면 묶음 추가 | PROD-2에 고객 개통, 묶음별 순차 배포 성공 |

이 순서는 `docs/ROADMAP.md`의 M10·M11에 반영했다. 부하 테스트를 통과로 볼 응답 시간 목표는 아직 정해야 한다.

ROADMAP 순서대로면 AWS는 M8·M9 뒤다. 다만 7.1은 AWS 없이도 할 수 있고, 주소와 테넌트를 연결하는 방식은 M8 알림 메일의 링크와 M9 포털 주소에도 쓰인다. 그래서 7.1의 5번을 M7.6으로 앞당겼다. 도메인 이름은 설정값이라 나중에 정해도 된다.

## 9. 결정 사항

권장안대로 진행하기로 한 것 (2026-12-07):

- 고객마다 DEV·PROD 인스턴스를 하나씩 제공한다.
- 공용 묶음으로 시작하고, 고객이 늘면 묶음을 추가한다. 전용 묶음은 필요한 고객에게만 제공한다.
- 내부 검증용 INT를 따로 둔다. 첫 고객 전까지는 INT만 운영해도 된다.
- 주소와 테넌트 연결(7.1의 5번)은 M7.6으로 앞당긴다.

아직 결정이 필요한 것:

| # | 질문 | 권장 |
|---|---|---|
| 1 | 실제 도메인 이름과 등록 계정 | 제품 도메인을 회사 도메인과 분리 |
| 2 | AWS 리전 | 고객이 국내 중심이면 서울(`ap-northeast-2`) |
| 3 | 배포 중 짧은 중단을 허용하는가 | 허용하고 점검 시간 공지. 무중단은 5.4 이후 |
| 4 | 부하 테스트의 응답 시간 목표 | 목록·폼 조회와 저장을 나눠 M11 전에 결정 |

비용은 리전, 크기, 묶음 수, 전용 고객 수가 정해진 뒤 AWS Pricing Calculator로 산정한다.

## 참고

- 내부: `docs/ROADMAP.md`, `docs/adr/ADR-001`~`ADR-006`, `ADR-008`, `docs/specs/platform/`, `docs/specs/apps/A-01-vulnerability.md`
- AWS: [ACM 인증서 특성](https://docs.aws.amazon.com/acm/latest/userguide/acm-certificate-characteristics.html), [ALB 한도](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-limits.html), [ALB 전달 헤더](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/x-forwarded-headers.html), [RDS PostgreSQL 권한](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Appendix.PostgreSQL.CommonDBATasks.Roles.rds_superuser.html)

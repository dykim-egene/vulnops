# ADR-005: 버전 관리와 릴리스 (Git · GHCR · 로컬 → INT → DEV → PROD)

- 상태: ACCEPTED (배포 인프라 부분은 M10에서 구체화 — 2026-12-01 로드맵 변경으로 M1.5→M10, PROD M4→M11)
- 날짜: 2026-11-26 (개정: 로컬 우선, SSM·RDS 결정 반영)
- 개정: 2026-12-07 — 내부 검증 환경 INT 추가, DEV를 고객 개발 환경으로 변경, 묶음별 순차 배포, HTTPS를 ALB+ACM으로 확정 (주소·묶음은 ADR-008)
- 절차(사람용): `docs/guides/local-dev-setup.md`, `docs/guides/docker-release-guide.md`

## 1. 환경 정의
| 환경 | 위치 | 용도 | 시기 |
|---|---|---|---|
| LOCAL | 개발자 PC: Windows + Docker Desktop + WSL2 Ubuntu | 개발·테스트·배포 리허설 | 지금 |
| INT | AWS EC2 (Rocky Linux) + RDS for PostgreSQL | 우리 팀의 통합 검증. 고객은 접속하지 않음 | M10 |
| DEV | AWS EC2 (Rocky Linux) + RDS for PostgreSQL | 고객의 개발 인스턴스, Update Set 작성 | M11 |
| PROD | AWS EC2 (Rocky Linux) + RDS for PostgreSQL | 고객의 운영 인스턴스 | M11 |
- INT·DEV·PROD는 **동일 구성**(EC2 + RDS + 같은 이미지)이며 크기·가용성 옵션·접근 권한·환경 설정만 다르다.
- DEV와 PROD는 여러 고객이 함께 쓰는 묶음으로 구성하고, 고객이 늘면 묶음을 추가한다 (ADR-008).
- INT/DEV/PROD는 Git 저장소나 브랜치가 아니라 **실행 인스턴스**다. 저장소 1개, 브랜치 `main` 1개. 고객별 브랜치나 소스 복사본을 만들지 않는다 (고객별 변경은 테넌트 스키마의 레코드).

## 2. 버전 종류와 관계
| 종류 | 형식 | 결정 주체 |
|---|---|---|
| 소스 | Git 커밋, 릴리스 태그 `vX.Y.Z` (SemVer) | 개발자 |
| 이미지 | GHCR `sha-{7자리}`, `X.Y.Z`, `X.Y`, `main` | CI 자동 |
| 메타데이터 | 앱·baseline 패키지 `manifest.version` | 패키지별 (ADR-004) |
- 이미지 `X.Y.Z` = 태그 `vX.Y.Z` 커밋의 `sha-…` 이미지와 같은 다이제스트
- 릴리스 노트에 포함된 패키지 버전 기록

## 3. Build once, deploy many
- main 머지 때 한 번만 빌드해 GHCR에 push. 릴리스는 재빌드 없이 재태깅(`docker buildx imagetools create`).
- `latest` 금지. 배포에는 불변 태그(`sha-…`, `X.Y.Z`)만.

## 4. 레지스트리
- `ghcr.io/{owner 소문자}/vulnops-server`, `…/vulnops-client`, Private
- CI push: `GITHUB_TOKEN`(`packages: write`). 서버 pull 자격증명은 M10에서 결정(AWS Secrets Manager 보관).

## 5. 배포 방식 (INT는 M10, DEV·PROD는 M11에서 구현)
- **흐름**

  | 시점 | 배포 대상 |
  |---|---|
  | main 머지 | INT에 `sha-…` 자동 배포 |
  | `vX.Y.Z` 태그 | 재태깅 → 고객 DEV 묶음 |
  | 관찰 기간(기본 1주) 후 승인 | PROD-1 → 확인 → 나머지 PROD 묶음을 차례로 |

  - main의 코드를 고객 DEV에 바로 배포하지 않는다. 긴급 패치도 같은 순서이며 관찰 기간만 줄인다.
  - 한 묶음이 실패하면 다음 묶음으로 넘어가지 않는다.
- **접속: AWS Systems Manager(SSM) Run Command.** 인바운드 SSH(22) 미개방.
  - GitHub Actions → OIDC → IAM Role(환경별, 최소 권한) → `ssm send-command` → 인스턴스에서 배포 스크립트 실행
  - Rocky Linux AMI에는 SSM Agent가 기본 설치되어 있지 않으므로 인스턴스 준비 단계에서 설치
  - 운영자 접속은 SSM Session Manager
- **DB: RDS for PostgreSQL** (INT/DEV/PROD 모두). DEV·PROD는 배포 전에 RDS 스냅샷을 만든다. 앱 컨테이너만 EC2에서 실행.
- **비밀값: AWS Secrets Manager / SSM Parameter Store**, 인스턴스 IAM Role로 조회
- **HTTPS: ALB + ACM** (환경별 와일드카드 인증서, ADR-008)
- 헬스체크는 `/actuator/health/readiness`. `/healthz`는 nginx만 확인하므로 쓰지 않는다.
- 승인: PROD 배포는 GitHub Environment `production` 필수 승인자
- 헬스체크 실패 시 직전 태그로 자동 롤백

## 6. DB 마이그레이션과 롤백
- Flyway는 expand/contract: 한 릴리스 안에서 컬럼 삭제·이름 변경 금지. 이미지 롤백이 항상 가능해야 한다.
- 새 스키마와 기본 레코드가 적용된 DB에서 이전 이미지가 기동하는지는 아직 검증하지 않았다. M10에서 INT로 롤백을 연습한다.

## 7. 메타데이터 이관과의 순서
- 이미지 배포 → 헬스체크 → Update Set/패키지 Commit. 패키지 manifest의 `requiresPlatform: ">=X.Y.Z"`로 검사 (미구현, M11).
- 관찰 기간에는 DEV가 PROD보다 새 버전이다. 새 버전 기능을 쓴 Update Set이 이전 버전 PROD에 들어가지 않도록 이 검사가 필요하다.

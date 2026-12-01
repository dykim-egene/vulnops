# ADR-005: 버전 관리와 릴리스 (Git · GHCR · 로컬 → DEV → PROD)

- 상태: ACCEPTED (배포 인프라 부분은 M10에서 구체화 — 2026-12-01 로드맵 변경으로 M1.5→M10, PROD M4→M11)
- 날짜: 2026-11-26 (개정: 로컬 우선, SSM·RDS 결정 반영)
- 절차(사람용): `docs/guides/local-dev-setup.md`, `docs/guides/docker-release-guide.md`

## 1. 환경 정의
| 환경 | 위치 | 용도 | 시기 |
|---|---|---|---|
| LOCAL | 개발자 PC: Windows + Docker Desktop + WSL2 Ubuntu | 개발·테스트·배포 리허설 | 지금 |
| DEV | AWS EC2 (Rocky Linux) + RDS for PostgreSQL | 통합 검증, Update Set 작성 | M10 |
| PROD | AWS EC2 (Rocky Linux) + RDS for PostgreSQL | 고객 서비스 | M11 |
- DEV와 PROD는 **동일 구성**(EC2 + RDS + 같은 이미지)이며 크기·접근 권한만 다르다.
- DEV/PROD는 Git 저장소나 브랜치가 아니라 **실행 인스턴스**다. 저장소 1개, 브랜치 `main` 1개.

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

## 5. 배포 방식 (M10에서 구현)
- **접속: AWS Systems Manager(SSM) Run Command.** 인바운드 SSH(22) 미개방.
  - GitHub Actions → OIDC → IAM Role(환경별, 최소 권한) → `ssm send-command` → 인스턴스에서 배포 스크립트 실행
  - Rocky Linux AMI에는 SSM Agent가 기본 설치되어 있지 않으므로 인스턴스 준비 단계에서 설치
  - 운영자 접속은 SSM Session Manager
- **DB: RDS for PostgreSQL** (DEV/PROD 모두). 배포 전 백업은 RDS 스냅샷. 앱 컨테이너만 EC2에서 실행.
- **비밀값: AWS Secrets Manager / SSM Parameter Store**, 인스턴스 IAM Role로 조회
- **HTTPS: ALB + ACM** (또는 비용 절감 시 EC2 내 리버스 프록시) — M10에서 결정
- 승인: GitHub Environment `production` 필수 승인자
- 헬스체크 실패 시 직전 태그로 자동 롤백

## 6. DB 마이그레이션과 롤백
- Flyway는 expand/contract: 한 릴리스 안에서 컬럼 삭제·이름 변경 금지. 이미지 롤백이 항상 가능해야 한다.

## 7. 메타데이터 이관과의 순서
- 이미지 배포 → 헬스체크 → Update Set/패키지 Commit. 패키지 manifest의 `requiresPlatform: ">=X.Y.Z"`로 검사.

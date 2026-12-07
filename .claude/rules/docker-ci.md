---
paths:
  - "docker/**"
  - "deploy/**"
  - "**/Dockerfile"
  - "**/*.Dockerfile"
  - "compose*.yaml"
  - ".github/**"
---

# Docker / CI / 배포 규칙
> 결정: `docs/adr/ADR-005-versioning-and-release.md`, 주소·묶음 `docs/adr/ADR-008-domain-and-cell.md` / 절차: `docs/guides/docker-release-guide.md`

## 이미지
- 파일: `docker/server.Dockerfile`, `docker/client.Dockerfile` (빌드 컨텍스트는 저장소 루트)
- server: 멀티스테이지 (gradle 빌드 → `eclipse-temurin:21-jre`), non-root, Spring Boot layered jar, `APP_VERSION` build-arg를 `/actuator/info`에 노출
- client: 멀티스테이지 (node 빌드 → nginx 비특권 이미지, 8080 포트), SPA fallback, `/api`·`/oauth`는 server로 프록시
- 베이스 이미지는 마이너 버전까지 고정. `latest` 금지.
- 이미지 안에 비밀값·`.env` 포함 금지. `.dockerignore`에 `.env*`, `node_modules`, `build`, `.git` 포함.
- OCI 라벨(`org.opencontainers.image.source` 등)은 `docker/metadata-action`이 붙인다 — GHCR 패키지가 저장소와 연결되는 근거이므로 제거 금지.

## 태그 (CI만 생성, 사람이 수동 push 금지)
| 태그 | 생성 시점 | 변경 가능 |
|---|---|---|
| `sha-{7자리}` | main 머지 빌드 | 불변 |
| `main` | main 머지 빌드 | 이동 (참고용, 배포에 사용 금지) |
| `X.Y.Z`, `X.Y` | `vX.Y.Z` 태그 push 시 재태깅 | `X.Y.Z` 불변 / `X.Y` 이동 |

## 워크플로
- `ci.yml` (PR): server 테스트·spotless / client lint·typecheck·test·npm audit / client E2E(Playwright, P-08 §8.5 샌드박스 PoC) / 이미지 빌드(push 안 함) / Trivy 스캔(CRITICAL·HIGH 실패)
- `release.yml`: main push → 빌드·GHCR push → INT 배포(M10) / `v*.*.*` 태그 → 재태깅 → 고객 DEV 배포 → `production` Environment 승인 → PROD 묶음 순차 배포(M11)
- 액션은 메이저 버전 이상으로 고정, `dependabot.yml`로 갱신. 서드파티 액션 추가는 사용자 승인 후.
- 권한은 job 단위 최소 권한 (`contents: read`, 필요한 job만 `packages: write`).
- 비밀값은 GitHub Environment(`int`, `dev`, `production`)별 secrets/vars로만. 워크플로 파일에 하드코딩 금지.

## 배포 (M10부터)
- 현재는 GHCR push까지만. 배포 job은 **AWS SSM Run Command + GitHub OIDC** 방식으로만 추가한다 (SSH 배포 금지, 장기 AWS Access Key를 secrets에 저장 금지).
- DB는 RDS(컨테이너 DB는 로컬 전용). 비밀값은 Secrets Manager/Parameter Store.
- Flyway는 expand/contract 원칙 (ADR-005 §6).

## 로컬 compose.yaml (Windows Docker Desktop + WSL2)
- `db`는 항상, `server`·`client`는 `profiles: [full]`. 포트는 `127.0.0.1`에만 바인딩.
- 로컬은 소스 빌드(`build:`). 배포용 구성은 별도 파일로 M10에서 작성.
- `server`는 `db` healthy 이후 기동. 셸 스크립트·gradlew는 LF 유지(`.gitattributes`).

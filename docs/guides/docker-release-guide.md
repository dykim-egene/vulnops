# Docker 이미지 버전 관리 · 릴리스 가이드 (GHCR)

> 대상: Docker 이미지 배포를 처음 하는 개발자 · 결정 근거: `docs/adr/ADR-005-versioning-and-release.md`
> 현재 단계: **LOCAL → GHCR까지.** AWS INT/DEV/PROD 배포(SSM, RDS) 절차는 M10에서 이 문서 8장에 추가한다.
> 로컬 환경 준비: `docs/guides/local-dev-setup.md`

---

## 1. 전체 흐름

```
LOCAL (Windows + WSL2)      GitHub                      GHCR                      AWS (M10~)
──────────────────────      ──────                      ────                      ───────────
개발·테스트 ── push ──▶ PR → CI (테스트·이미지 빌드·스캔)
                         │ merge
                         ▼
                       main ── 빌드 1회 ──▶ vulnops-server:sha-a1b2c3d ──▶ INT (자동)
                         │                  vulnops-client:sha-a1b2c3d
                         │ git tag v1.2.0
                         ▼
                      재태깅(재빌드 X) ──▶ :1.2.0, :1.2  (같은 이미지) ──▶ DEV ──▶ PROD (승인 후)
```
핵심 원칙
1. **이미지는 한 번만 빌드한다.** INT와 DEV에서 검증한 그 이미지가 PROD로 간다.
2. **배포에는 바뀌지 않는 태그만 쓴다.** (`sha-…`, `1.2.0`) `latest`·`main`으로 배포하지 않는다.
3. **INT/DEV/PROD는 서버(인스턴스)다.** Git 저장소·브랜치는 하나(`main`)뿐이다.

---

## 2. 용어

| 용어 | 뜻 | 비유 |
|---|---|---|
| 이미지 | OS 일부 + JRE + 우리 jar를 묶은 읽기 전용 패키지 | 설치 파일 |
| 컨테이너 | 이미지를 실행한 것 | 실행 중인 프로그램 |
| 레지스트리 | 이미지 저장소 (GHCR = `ghcr.io`) | Maven Central |
| 태그 | 이미지 이름표 (`1.2.0`, `sha-a1b2c3d`) | Git 태그 |
| 다이제스트 | 이미지 내용 해시 (`sha256:…`) | Git 커밋 해시 |
| 불변 태그 | 다른 이미지로 옮기지 않는 태그 (`1.2.0`, `sha-…`) | |
| 이동 태그 | 계속 최신으로 옮겨지는 태그 (`main`, `1.2`) | 브랜치 |

> 이미지 하나에 태그 여러 개가 붙는 것이 정상이다: `sha-a1b2c3d` = `1.2.0` = `1.2`.

---

## 3. 버전 규칙 (SemVer)

`vMAJOR.MINOR.PATCH` — 예: `v0.3.0`

| 올리는 것 | 언제 |
|---|---|
| PATCH | 버그 수정만 |
| MINOR | 기능 추가, 하위 호환 유지 |
| MAJOR | 하위 호환 깨짐 (API 제거, 패키지 형식 변경) |

- 정식 출시 전은 `0.x.y`. **마일스톤 하나 완료 = MINOR 하나** (M1 → `v0.1.0`)

| Git 이벤트 | 생성 이미지 태그 |
|---|---|
| main 머지 (커밋 a1b2c3d…) | `sha-a1b2c3d`, `main` |
| `git tag v1.2.0` push | `1.2.0`, `1.2` 추가 |

---

## 4. 최초 1회 설정 (GitHub · GHCR)

1. **브랜치 보호** (Settings → Branches → `main`): PR 필수, CI 통과 필수(`Server test`, `Client test`, `Image build & scan`), 직접 push 금지
2. **Actions 권한** (Settings → Actions → General): Workflow permissions는 기본 "Read repository contents" 유지 — 필요한 job만 워크플로 안에서 `packages: write` 선언
3. 첫 main 머지 후 GitHub → **Packages**에 `vulnops-server`, `vulnops-client` 생성 확인
   - Package settings → Visibility **Private**
   - Manage Actions access에 이 저장소가 연결돼 있는지 확인
4. 내 PC에서 GHCR 이미지를 받아 보고 싶으면 `read:packages` 권한 토큰 발급 후:
   ```bash
   echo "<토큰>" | docker login ghcr.io -u <GitHub 사용자명> --password-stdin
   docker pull ghcr.io/<owner>/vulnops-server:sha-a1b2c3d
   ```
   (GHCR 인증에 쓸 수 있는 토큰 종류는 발급 시점 GitHub 문서 확인)

---

## 5. 일상 작업

### 5-1. 기능 개발 → main
```bash
git switch -c feat/P-01-core-schema
# 개발 → 로컬 테스트 (local-dev-setup.md 3~4장)
git push -u origin feat/P-01-core-schema
gh pr create --fill          # 또는 GitHub 화면에서 PR
```
CI 통과 → 머지 → Actions의 **Release** 워크플로가 `sha-…` 이미지를 GHCR에 push.

### 5-2. 마일스톤 릴리스 태그
```bash
git switch main && git pull
git tag -a v0.1.0 -m "M1 코어 스키마 + 기본 레코드"
git push origin v0.1.0
```
→ Release 워크플로의 `Promote` job이 같은 이미지에 `0.1.0`, `0.1` 태그 추가 → GitHub Releases에 릴리스 노트 작성 (변경 내용, 패키지 버전, 마이그레이션 여부)

> 태그는 **main에서 빌드가 끝난 커밋**에만 붙인다. 아니면 `sha-…` 이미지가 없어 Promote가 실패한다(의도된 안전장치).

### 5-3. 로컬에서 GHCR 이미지로 확인 (선택)
CI가 만든 이미지가 로컬에서도 뜨는지 확인하는 방법. `compose.yaml`의 build 대신 image를 쓰는 임시 실행:
```bash
OWNER=<owner 소문자>; TAG=sha-a1b2c3d
docker compose up -d db
docker run --rm --network vulnops-local_default -p 127.0.0.1:8080:8080 \
  --env-file .env -e SPRING_PROFILES_ACTIVE=local \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/vulnops \
  -e SPRING_DATASOURCE_USERNAME=vulnops -e SPRING_DATASOURCE_PASSWORD=vulnops_local \
  ghcr.io/$OWNER/vulnops-server:$TAG
```

---

## 6. 마이그레이션과 롤백의 관계
- 이미지 롤백은 **코드만** 되돌린다. DB는 그대로다.
- 그래서 Flyway는 expand/contract:
  - 릴리스 N: 새 컬럼 추가, 구·신 코드 모두 동작
  - 릴리스 N+1: 구 컬럼 사용 중단
  - 릴리스 N+2: 구 컬럼 삭제
- AWS 환경에서는 PROD 배포 직전 RDS 스냅샷이 최후의 복구 수단 (M1.5/M4에서 절차 추가)

---

## 7. 문제 해결

| 증상 | 원인 | 조치 |
|---|---|---|
| CI push `denied: permission_denied` | job에 `packages: write` 없음 / 패키지-저장소 연결 안 됨 | release.yml 권한, 패키지 Actions access 확인 |
| `unauthorized` (pull) | GHCR 로그인 안 됨 / 토큰 만료 | 4장 4번 재실행 |
| `manifest unknown` | 태그 없음 | GHCR Versions에서 태그 확인 |
| Promote "이미지가 없습니다" | main 빌드 전 태그 | `git tag -d v1.2.0 && git push origin :refs/tags/v1.2.0` 후 빌드 완료 뒤 재생성 |
| `invalid reference format` | owner 대문자 | 이미지 이름은 소문자 |

---

## 8. AWS INT/DEV/PROD 배포 (M10에서 작성 예정)
결정된 사항 (ADR-005 §5, ADR-008):
- main 머지 → INT(내부 검증) / `vX.Y.Z` 태그 → 고객 DEV → 관찰 기간·승인 → PROD 묶음을 차례로
- EC2 Rocky Linux + RDS for PostgreSQL, INT/DEV/PROD 동일 구성
- 배포 접속은 SSM Run Command (GitHub OIDC → IAM Role), SSH 포트 미개방
- 비밀값은 Secrets Manager/Parameter Store, PROD 배포는 GitHub Environment 승인
작성할 내용: VPC·보안 그룹, IAM Role/OIDC 설정, SSM Agent 설치, Docker 설치(Rocky), 배포 스크립트, RDS 스냅샷 백업, 롤백, HTTPS

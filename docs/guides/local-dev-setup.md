# 로컬 개발 환경 가이드 (Windows + Docker Desktop + WSL2 Ubuntu)

> 대상: 이 프로젝트를 Windows PC에서 개발·테스트하는 개발자
> 원칙: **모든 개발 작업은 WSL2 Ubuntu 안에서** 한다. Windows(PowerShell, `C:\`)에서는 브라우저·IDE 화면만 쓴다.

---

## 1. 구성 한눈에 보기

```
Windows
 ├─ 브라우저 ──────────────▶ http://localhost:5173 (Vite) / :8080 (API) / :3000 (컨테이너 client)
 ├─ IDE (VS Code + WSL 확장 / IntelliJ) ─▶ WSL 안의 소스를 직접 편집
 └─ Docker Desktop (WSL2 엔진)
        ▲
        │ WSL Integration
 WSL2 Ubuntu
  ├─ ~/projects/vulnops        ← 저장소는 반드시 여기 (/mnt/c 아래 금지)
  ├─ git, JDK 21, Node 24, Claude Code
  └─ docker / docker compose 명령 → Docker Desktop 엔진 사용
```

## 2. 1회 설치

### 2-1. Docker Desktop 설정 (Windows)
1. Settings → General → **Use the WSL 2 based engine** 체크
2. Settings → Resources → **WSL integration** → 사용하는 Ubuntu 배포판 켜기
3. Apply & restart

### 2-2. WSL 메모리 설정 (Windows)
Gradle + Testcontainers + Vite를 동시에 돌리면 메모리가 많이 든다. `C:\Users\<사용자>\.wslconfig` 파일:
```ini
[wsl2]
memory=8GB        # PC 메모리의 절반 정도 (16GB PC 기준)
processors=4
swap=4GB
```
저장 후 PowerShell에서 `wsl --shutdown` → Docker Desktop 다시 시작.

### 2-3. Ubuntu 안에 개발 도구 설치
```bash
# 확인: Docker Desktop 연결
docker version
docker run --rm hello-world

# 기본 도구
sudo apt update && sudo apt install -y git curl unzip zip jq build-essential

# JDK 21 (Ubuntu 24.04 기준 패키지)
sudo apt install -y openjdk-21-jdk
java -version

# Node 24 LTS (nvm으로 버전 관리)
curl -fsSL https://raw.githubusercontent.com/nvm-sh/nvm/master/install.sh | bash
exec $SHELL
nvm install 24 && nvm alias default 24
node -v && npm -v

# GitHub CLI (PR·Actions 확인용, Claude Code도 사용)
sudo apt install -y gh && gh auth login
```
- Claude Code는 **WSL Ubuntu 안에** 설치하고 저장소 폴더에서 실행한다. 설치 방법은 공식 문서(code.claude.com/docs) 기준으로 진행.

### 2-4. Git 설정
```bash
git config --global user.name  "이름"
git config --global user.email "메일"
git config --global core.autocrlf input     # 줄바꿈 LF 유지
git config --global init.defaultBranch main
```
- 저장소의 `.gitattributes`가 LF를 강제한다. `gradlew`, `*.sh`가 CRLF가 되면 `bad interpreter: /bin/bash^M` 오류가 난다.

### 2-5. 저장소 위치
```bash
mkdir -p ~/projects && cd ~/projects
git clone https://github.com/<owner>/vulnops.git   # 또는 새로 git init
cd vulnops
cp .env.example .env                                 # 로컬 값 사용, 커밋 금지
```
- **`/mnt/c/...`(Windows 드라이브)에 두지 않는다.** Gradle·npm 속도가 크게 느려지고, Vite가 파일 변경을 감지하지 못하며, 권한·줄바꿈 문제가 생긴다.
- Windows 탐색기에서 보고 싶으면 주소창에 `\\wsl$\Ubuntu\home\<사용자>\projects\vulnops`

### 2-6. IDE
- **VS Code**: "WSL" 확장 설치 → Ubuntu에서 `code .` 실행 (서버 쪽이 WSL에서 동작)
- **IntelliJ IDEA**: `\\wsl$\Ubuntu\...` 경로의 프로젝트 열기 → Project SDK를 WSL의 JDK 21로 지정, Gradle도 WSL JDK 사용

---

## 3. 로컬 실행 방식 두 가지

| 방식 | 언제 | 명령 |
|---|---|---|
| **A. 하이브리드** (일상 개발) | 코드 수정 → 바로 확인 | DB만 컨테이너, server·client는 로컬 프로세스 |
| **B. 전체 컨테이너** (PR 전 확인) | 이미지가 실제로 잘 뜨는지 | db + server + client 모두 컨테이너 |

### A. 하이브리드 (빠름)
```bash
# 터미널 1: DB
docker compose up -d db

# 터미널 2: 서버 (local 프로필 → localhost:5432 접속)
cd server && ./gradlew bootRun --args='--spring.profiles.active=local'

# 터미널 3: 화면 (Vite, /api → localhost:8080 프록시)
cd client && npm install && npm run dev
```
→ 브라우저에서 http://localhost:5173

### B. 전체 컨테이너 (배포와 같은 이미지)
```bash
docker compose --profile full up -d --build
docker compose logs -f server
```
→ 브라우저에서 http://localhost:3000, 헬스체크 http://localhost:8080/actuator/health

### 정리 / 초기화
```bash
docker compose --profile full down          # 컨테이너 정지 (데이터 유지)
docker compose --profile full down -v       # DB 데이터까지 삭제 (테넌트 프로비저닝부터 다시)
```

---

## 4. 테스트
```bash
cd server && ./gradlew test --console=plain -q      # Testcontainers가 PostgreSQL을 자동으로 띄움
cd client && npm run lint && npm run typecheck && npm run test -- --run
```
- Testcontainers는 Docker Desktop을 그대로 사용한다. 실행 중 `docker ps`에 `testcontainers/ryuk`, `postgres` 컨테이너가 잠깐 보이는 게 정상.

---

## 5. 로컬에서 배포 리허설 (DEV 구축 전 연습)
DEV에 올리기 전에, CI가 만들 이미지와 같은 방식으로 로컬에서 이미지를 만들어 태그를 붙여 본다.
```bash
TAG="sha-$(git rev-parse --short=7 HEAD)"
docker build -f docker/server.Dockerfile -t vulnops-server:$TAG --build-arg APP_VERSION=$TAG .
docker build -f docker/client.Dockerfile -t vulnops-client:$TAG .
docker image ls | grep vulnops
```
- 태그 규칙·버전 개념은 `docs/guides/docker-release-guide.md` 1~3장 참고.

---

## 6. 자주 겪는 문제

| 증상 | 원인 | 조치 |
|---|---|---|
| WSL에서 `docker: command not found` | WSL integration 꺼짐 | 2-1의 2번 확인 → Docker Desktop 재시작 |
| `permission denied ... docker.sock` | Docker Desktop 미실행 / 연결 끊김 | Docker Desktop 실행 → PowerShell `wsl --shutdown` 후 재시도 |
| 빌드·npm install이 매우 느림 | 저장소가 `/mnt/c` 아래 | `~/projects`로 다시 clone |
| Vite 화면이 수정해도 안 바뀜 | `/mnt/c` 아래에서 파일 감지 실패 | 위와 동일 |
| `bad interpreter: /bin/bash^M` | CRLF 줄바꿈 | `git config core.autocrlf input` 후 `git rm --cached -r . && git reset --hard` |
| `./gradlew: Permission denied` | 실행 권한 없음 | `chmod +x server/gradlew && git update-index --chmod=+x server/gradlew` |
| 5432 포트 사용 중 | Windows에 PostgreSQL이 이미 설치됨 | 해당 서비스 중지 또는 `.env`의 `POSTGRES_PORT` 변경 |
| Gradle·컨테이너가 갑자기 종료 | WSL 메모리 부족 | 2-2 `.wslconfig` 메모리 상향 |
| Testcontainers가 Docker를 못 찾음 | WSL integration 꺼짐 / Docker Desktop 미실행 | `docker ps`가 되는지 먼저 확인 |

---

## 7. 체크리스트
- [ ] `docker run --rm hello-world` 성공 (WSL 안에서)
- [ ] `java -version` 21, `node -v` 24
- [ ] 저장소가 `~/projects/vulnops`에 있음
- [ ] `.env` 생성 (커밋 안 됨 확인: `git status`에 안 보임)
- [ ] 방식 A로 화면 접속 성공
- [ ] 방식 B로 health `UP`
- [ ] `./gradlew test`에서 Testcontainers 테스트 통과

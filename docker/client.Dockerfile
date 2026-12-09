# syntax=docker/dockerfile:1
# 빌드 컨텍스트: 저장소 루트 (docker build -f docker/client.Dockerfile .)

# ── build ─────────────────────────────────────────────
FROM node:26.14-alpine AS build
WORKDIR /workspace
COPY client/package.json client/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY client/ ./
RUN npm run build

# ── runtime (nginx 비특권, 8080) ─────────────────────
FROM nginxinc/nginx-unprivileged:1.31-alpine AS runtime
# 베이스 이미지 재빌드 주기 사이에 나온 OS 보안 패치 반영 (Trivy CRITICAL/HIGH 게이트)
USER root
# 저장소 CDN 일시 오류(TLS 등)로 빌드가 깨지지 않게 3회까지 재시도. 끝내 실패하면 빌드 실패 (패치 누락 방지)
RUN for i in 1 2 3; do apk upgrade --no-cache && exit 0; echo "apk upgrade 재시도 $i/3" >&2; sleep 10; done; exit 1
USER 101
# 프록시 대상 server. 템플릿은 기동 시 envsubst로 conf.d에 렌더링된다.
ENV VULNOPS_SERVER_UPSTREAM=http://server:8080
COPY docker/nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /workspace/dist /usr/share/nginx/html
EXPOSE 8080

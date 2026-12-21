# syntax=docker/dockerfile:1
# 빌드 컨텍스트: 저장소 루트 (docker build -f docker/server.Dockerfile .)

# ── build ─────────────────────────────────────────────
FROM eclipse-temurin:21.0.13.1_2-jdk-noble AS build
WORKDIR /workspace
# 의존성 레이어 캐시: 빌드 스크립트 먼저 복사
COPY server/gradlew server/settings.gradle.kts server/build.gradle.kts ./
COPY server/gradle ./gradle
RUN --mount=type=cache,target=/root/.gradle ./gradlew dependencies --no-daemon -q > /dev/null
COPY server/src ./src
RUN --mount=type=cache,target=/root/.gradle ./gradlew bootJar --no-daemon -q -x test \
 && java -Djarmode=tools -jar build/libs/vulnops-server-*.jar extract --layers --launcher --destination /extracted

# ── runtime ───────────────────────────────────────────
FROM eclipse-temurin:21.0.13.1_2-jre-noble
ARG APP_VERSION=dev
ENV APP_VERSION=${APP_VERSION} \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# 베이스 이미지가 갱신되기 전 나온 OS 보안 패치 (Trivy HIGH: glibc CVE-2026-136270, shadow-utils CVE-2026-150246). 베이스 이미지를 올리면 다시 확인한다
RUN apt-get update \
 && apt-get install -y --no-install-recommends --only-upgrade libc-bin libc6 locales login passwd \
 && rm -rf /var/lib/apt/lists/*
RUN groupadd --system --gid 10001 vulnops \
 && useradd --system --uid 10001 --gid vulnops --no-create-home --shell /usr/sbin/nologin vulnops
WORKDIR /app
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]

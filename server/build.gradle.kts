import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID

plugins {
    java
    id("org.springframework.boot") version "4.2.1"
    id("io.spring.dependency-management") version "1.1.7"
    id("com.diffplug.spotless") version "8.12.0"
}

group = "com.vulnops"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    // P-04: JWT 발급·검증 (Nimbus JOSE, 사용자 승인 2026-12-01)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    // Argon2PasswordEncoder (security.md: Argon2/BCrypt)
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // P-06 / ADR-003: 서버 스크립트 샌드박스 (GraalJS Community, SandboxPolicy.CONSTRAINED, 사용자 승인 2026-12-01)
    implementation("org.graalvm.polyglot:polyglot:25.6.5.1")
    implementation("org.graalvm.polyglot:js-community:25.6.5.1")
    // html 필드 저장 시 sanitize (P-08 §6.6)
    implementation("org.jsoup:jsoup:1.24.1")
    // P-10 §6.5 Outbound REST: DnsResolver로 검사한 IP에만 연결 (SSRF·DNS rebinding, 사용자 승인 2026-12-04, 버전은 Spring Boot 관리)
    implementation("org.apache.httpcomponents.client5:httpclient5")
    // P-12 §B 알림 메일 SMTP 발송 (사용자 승인 2026-12-09, 버전은 Spring Boot 관리)
    implementation("org.springframework.boot:spring-boot-starter-mail")
    // 위 starter에 든 SMTP 구현. 응답 코드로 재시도 여부를 정하려고 직접 쓴다
    implementation("org.eclipse.angus:angus-mail")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // 설정이 다른 Spring 컨텍스트가 JVM 하나에 20개 넘게 쌓여 기본값 512MB로는 모자라다
    maxHeapSize = "2g"
}

// Docker 이미지에서 layered jar만 사용하므로 plain jar는 만들지 않는다.
tasks.named<Jar>("jar") {
    enabled = false
}

// 고정 sys_id(UUID v7) 생성: ./gradlew newSysId -Pcount=5  (baseline 레코드용, .claude/rules/db-schema.md)
tasks.register("newSysId") {
    group = "vulnops"
    description = "Prints new UUID v7 values for fixed sys_ids."
    val count = (findProperty("count") as String?)?.toInt() ?: 1
    doLast {
        val random = SecureRandom()
        repeat(count) {
            val b = ByteArray(16).also(random::nextBytes)
            val ms = System.currentTimeMillis()
            for (i in 0 until 6) b[i] = (ms ushr (40 - 8 * i)).toByte()
            b[6] = ((b[6].toInt() and 0x0f) or 0x70).toByte()
            b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
            val buf = ByteBuffer.wrap(b)
            println(UUID(buf.long, buf.long))
            Thread.sleep(1)
        }
    }
}

// 패키지 JSON 정렬(entries: table → sysId) + manifest.checksum 재계산: ./gradlew packageChecksum
tasks.register<JavaExec>("packageChecksum") {
    group = "vulnops"
    description = "Sorts package entries and rewrites manifest.checksum in src/main/resources/packages and apps/*."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "com.vulnops.platform.updateset.pkg.PackageChecksumTool"
    args(layout.projectDirectory.dir("src/main/resources/packages").asFile.absolutePath)
    args(rootDir.resolve("../apps").listFiles { f -> f.isDirectory }.orEmpty().sorted().map { it.absolutePath })
}

spotless {
    java {
        googleJavaFormat()
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("*.gradle.kts")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

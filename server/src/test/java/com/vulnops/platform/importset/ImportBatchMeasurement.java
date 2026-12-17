package com.vulnops.platform.importset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 묶음 하나의 잠금 시간 측정 (P-14 §5.3·§12). 자동 번호의 카운터 행은 첫 저장부터 커밋까지 잠기므로 묶음의 트랜잭션 시간을 잰다. 변환 엔진(2단계)이 하는 일
 * 중 일치 조회와 저장만 흉내 낸다: 행마다 자산·CVE·취약점을 찾고 만든다. 기계에 따라 값이 달라 CI에서는 돌리지 않는다.
 *
 * <pre>IMPORT_MEASURE=1 ./gradlew test --tests '*ImportBatchMeasurement' -i | grep IMPORT-MEASURE
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "IMPORT_MEASURE", matches = "1")
class ImportBatchMeasurement extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of("importperf");
  private static final String PASSWORD = "import-perf-password-1";
  private static final int WARM_UP = 5;
  private static final int BATCHES = 15;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Test
  void batchLockTime() throws Exception {
    provisioner.provision(TENANT, "Import measurement", PASSWORD);
    install(TestLogin.bearer(mvc, TENANT.value(), "admin", PASSWORD));
    UUID admin =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql("SELECT sys_id FROM sys_user WHERE user_name = 'admin'")
                    .query(UUID.class)
                    .single());
    RecordContext ctx =
        new RecordContext(
            TENANT,
            admin,
            "admin",
            Set.of("admin", "x_vuln.admin", "x_vuln.analyst"),
            false,
            CaptureMode.CURRENT,
            false,
            null,
            null,
            null);
    for (int size : List.of(50, 100, 200)) {
      List<Long> times = new ArrayList<>();
      for (int b = 0; b < WARM_UP + BATCHES; b++) {
        long ms = batch(ctx, size + "-" + b, size);
        if (b >= WARM_UP) {
          times.add(ms);
        }
      }
      times.sort(null);
      System.out.printf(
          "IMPORT-MEASURE rows=%d median=%dms max=%dms per-row=%.1fms%n",
          size,
          times.get(times.size() / 2),
          times.getLast(),
          times.stream().mapToLong(Long::longValue).average().orElse(0) / size);
    }
    Long findings =
        tenantJdbc.inTenant(
            TENANT, j -> j.sql("SELECT count(*) FROM x_vuln_finding").query(Long.class).single());
    assertThat(findings).isEqualTo((long) (WARM_UP + BATCHES) * (50 + 100 + 200));
  }

  private long batch(RecordContext ctx, String key, int size) {
    long start = System.nanoTime();
    tenantJdbc.inTenant(
        TENANT,
        outer -> {
          for (int i = 0; i < size; i++) {
            String id = key + "-" + i;
            tenantJdbc.inSavepoint(TENANT, j -> row(ctx, id));
          }
          return null;
        });
    return (System.nanoTime() - start) / 1_000_000;
  }

  private Object row(RecordContext ctx, String id) {
    String host = "host-" + id;
    String cve = "CVE-2026-" + String.format("%06d", Math.floorMod(id.hashCode(), 1_000_000));
    UUID asset =
        find(ctx, "x_vuln_asset", "hostname=" + host, Map.of("hostname", host, "name", host));
    UUID cveId = find(ctx, "x_vuln_cve", "cve_id=" + cve, Map.of("cve_id", cve));
    find(
        ctx,
        "x_vuln_finding",
        "asset=" + asset + "^cve=" + cveId + "^active=true^ORstate=6",
        Map.of(
            "asset",
            asset,
            "cve",
            cveId,
            "severity",
            "HIGH",
            "short_description",
            "Finding " + id));
    return null;
  }

  private UUID find(RecordContext ctx, String table, String query, Map<String, Object> values) {
    return records
        .query(ctx, table, EncodedQuery.parse(query), 2, 0, DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst()
        .orElseGet(() -> records.insert(ctx, table, values))
        .sysId();
  }

  private void install(String token) throws Exception {
    MvcTestResult imported =
        post(token, "import", Files.readString(Path.of("../apps/x_vuln/x_vuln-1.4.0.json")));
    String remote = "remote/" + JsonPath.read(body(imported), "$.result.sysId");
    List<Map<String, Object>> problems =
        JsonPath.read(body(post(token, remote + "/preview", null)), "$.result.problems");
    assertThat(problems).isEmpty();
    assertThat(post(token, remote + "/commit", null)).hasStatusOk();
  }

  private MvcTestResult post(String token, String path, String content) {
    var request = mvc.post().uri("/api/v1/updateset/" + path).header("Authorization", token);
    return (content == null
            ? request
            : request.contentType(MediaType.APPLICATION_JSON).content(content))
        .exchange();
  }

  private static String body(MvcTestResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }
}

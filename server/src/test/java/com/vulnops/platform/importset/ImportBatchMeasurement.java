package com.vulnops.platform.importset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * 묶음 하나의 잠금 시간 측정 (P-14 §5.3·§12). 자동 번호의 카운터 행은 첫 저장부터 커밋까지 잠기므로 묶음의 트랜잭션 시간을 잰다. 실제 변환 엔진으로
 * 10,000행을 자산·CVE·취약점 맵 3개에 넣는다. 기계에 따라 값이 달라 CI에서는 돌리지 않는다.
 *
 * <pre>IMPORT_MEASURE=1 ./gradlew test --tests '*ImportBatchMeasurement' -i | grep IMPORT-MEASURE
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "IMPORT_MEASURE", matches = "1")
class ImportBatchMeasurement extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of("importperf");
  private static final String PASSWORD = "import-perf-password-1";
  private static final int ROWS = 10_000;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired List<JobHandler> handlers;
  @Autowired JobUserResolver users;

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Test
  void batchLockTime() throws Exception {
    provisioner.provision(TENANT, "Import measurement", PASSWORD);
    String token = TestLogin.bearer(mvc, TENANT.value(), "admin", PASSWORD);
    install(token);
    String api = "global.measure";
    String source =
        create(
            token,
            "sys_import_source",
            Map.of("name", "Measure", "api_name", api, "format", "csv"));
    String asset = map(token, source, "x_vuln_asset", 10);
    entry(token, asset, "hostname", Map.of("source_column", "host", "match_key", true));
    entry(token, asset, "name", Map.of("source_column", "host", "apply_on", "insert"));
    String cve = map(token, source, "x_vuln_cve", 20);
    entry(token, cve, "cve_id", Map.of("source_column", "cve", "match_key", true));
    String finding = map(token, source, "x_vuln_finding", 30);
    entry(
        token,
        finding,
        "asset",
        Map.of("source_column", "host", "match_key", true, "reference_field", "hostname"));
    entry(
        token,
        finding,
        "cve",
        Map.of("source_column", "cve", "match_key", true, "reference_field", "cve_id"));
    entry(
        token,
        finding,
        "severity",
        Map.of("source_column", "severity", "value_map", "{\"High\":\"HIGH\"}"));
    entry(token, finding, "source", Map.of("value_from", "constant", "constant_value", "IMPORT"));
    entry(token, finding, "short_description", Map.of("source_column", "title"));

    StringBuilder csv = new StringBuilder("host,cve,severity,title\n");
    for (int i = 0; i < ROWS; i++) {
      csv.append("host-")
          .append(i % 2_000)
          .append(",CVE-2026-")
          .append(String.format("%06d", i % 3_000))
          .append(",High,Finding ")
          .append(i)
          .append('\n');
    }
    MvcTestResult up =
        mvc.post()
            .uri("/api/v1/import/sources/" + api + "/sets?run=true")
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(csv.toString().getBytes(StandardCharsets.UTF_8))
            .exchange();
    assertThat(up.getResponse().getStatus()).as(body(up)).isEqualTo(201);
    String set = JsonPath.read(body(up), "$.result.sys_id");

    JobHandler handler =
        handlers.stream()
            .filter(h -> h.type().equals(ImportBatchJob.TYPE))
            .findFirst()
            .orElseThrow();
    List<Long> times = new ArrayList<>();
    long total = System.nanoTime();
    while (true) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, payload::text AS payload, run_user FROM sys_job"
                              + " WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                      .param(ImportBatchJob.TYPE)
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        break;
      }
      UUID id = (UUID) ready.getFirst().get("sys_id");
      RecordContext ctx = users.byId(TENANT, (UUID) ready.getFirst().get("run_user"));
      Job job =
          new Job(
              id,
              ImportBatchJob.TYPE,
              ImportBatchJob.TYPE,
              (String) ready.getFirst().get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              ctx.actor(),
              null,
              0,
              null,
              null);
      long start = System.nanoTime();
      tenantJdbc.inTenant(
          TENANT,
          j -> {
            handler.run(ctx, job);
            return j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?").param(id).update();
          });
      long ms = (System.nanoTime() - start) / 1_000_000;
      times.add(ms);
      if (ms > 2000) {
        System.out.printf("IMPORT-MEASURE slow batch #%d %dms%n", times.size(), ms);
      }
    }
    long totalMs = (System.nanoTime() - total) / 1_000_000;
    List<Long> sorted = new ArrayList<>(times);
    sorted.sort(null);
    System.out.printf(
        "IMPORT-MEASURE rows=%d maps=3 batches=%d first=%dms median=%dms p95=%dms max=%dms over2s=%d"
            + " total=%ds per-row=%.1fms%n",
        ROWS,
        times.size(),
        times.getFirst(),
        sorted.get(sorted.size() / 2),
        sorted.get(sorted.size() * 95 / 100),
        sorted.getLast(),
        sorted.stream().filter(t -> t > 2000).count(),
        totalMs / 1000,
        (double) totalMs / ROWS);
    MvcTestResult done =
        mvc.get().uri("/api/v1/import/sets/" + set).header("Authorization", token).exchange();
    assertThat((String) JsonPath.read(body(done), "$.result.state"))
        .as(body(done))
        .isEqualTo("completed");
    Long findings =
        tenantJdbc.inTenant(
            TENANT, j -> j.sql("SELECT count(*) FROM x_vuln_finding").query(Long.class).single());
    assertThat(findings).isEqualTo(6_000L);
  }

  private String map(String token, String source, String table, int order) {
    return create(
        token,
        "sys_transform_map",
        Map.of("name", table, "source", source, "target_table", table, "order", order));
  }

  private void entry(String token, String map, String field, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("map", map);
    v.put("target_field", field);
    create(token, "sys_transform_entry", v);
  }

  private String create(String token, String table, Map<String, Object> values) {
    try {
      MvcTestResult r =
          mvc.post()
              .uri("/api/v1/table/" + table)
              .header("Authorization", token)
              .contentType(MediaType.APPLICATION_JSON)
              .content(JSON.writeValueAsString(values))
              .exchange();
      assertThat(r.getResponse().getStatus()).as(table + " " + body(r)).isEqualTo(201);
      return JsonPath.read(body(r), "$.result.sys_id");
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private void install(String token) throws Exception {
    MvcTestResult imported =
        post(
            token,
            "import",
            Files.readString(Path.of("src/test/resources/apps/x_vuln-1.4.0.json")));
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

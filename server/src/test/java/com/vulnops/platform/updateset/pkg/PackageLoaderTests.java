package com.vulnops.platform.updateset.pkg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.AbstractIntegrationTest;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.node.ObjectNode;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PackageLoaderTests extends AbstractIntegrationTest {

  private static final TenantKey T = TenantKey.of("pkg_t");
  private static final List<String> BASELINE_TABLES =
      List.of(
          "sys_scope",
          "sys_glide_object",
          "sys_db_object",
          "sys_dictionary",
          "sys_choice",
          "sys_user_role",
          "sys_user_role_contains",
          "sys_security_acl",
          "sys_security_acl_role",
          "sys_properties",
          "sys_number");

  @Autowired TenantProvisioner provisioner;
  @Autowired PackageLoader loader;
  @Autowired PackageCatalog catalog;
  @Autowired TenantJdbc tenantJdbc;

  @BeforeAll
  void provision() {
    provisioner.provision(T, "Package tests", "package-test-password");
  }

  /** 테이블별 (레코드 수, sys_mod_count 합, 최종 수정 시각) */
  private Map<String, List<Object>> snapshot() {
    return tenantJdbc.inTenant(
        T,
        j ->
            BASELINE_TABLES.stream()
                .collect(
                    java.util.stream.Collectors.toMap(
                        t -> t,
                        t ->
                            List.<Object>copyOf(
                                j.sql(
                                        "SELECT count(*), sum(sys_mod_count), max(sys_updated_on)::text FROM "
                                            + t)
                                    .query()
                                    .singleRow()
                                    .values()))));
  }

  private long historyCount() {
    return tenantJdbc.inTenant(
        T, j -> j.sql("SELECT count(*) FROM sys_package_history").query(Long.class).single());
  }

  @Test
  void reapplyingSamePackagesChangesNothing() {
    // 다른 테스트가 다른 checksum을 기록했을 수 있으므로 현재 패키지로 한 번 맞춘 뒤 비교한다.
    provisioner.upgrade(T);
    Map<String, List<Object>> before = snapshot();
    long history = historyCount();

    List<PackageApplyResult> results = provisioner.upgrade(T);

    assertThat(results)
        .extracting(PackageApplyResult::status)
        .containsOnly(PackageApplyResult.Status.UNCHANGED);
    assertThat(snapshot()).isEqualTo(before);
    assertThat(historyCount()).isEqualTo(history);
  }

  @Test
  void newChecksumWithSameContentKeepsModCount() {
    Map<String, List<Object>> before = snapshot();
    PackageDocument core = byName("baseline-core");
    PackageDocument rebuilt = withChecksum(core, "sha256:same-content-new-build");

    PackageApplyResult result = loader.apply(T, rebuilt);

    assertThat(result.status()).isEqualTo(PackageApplyResult.Status.APPLIED);
    assertThat(result.inserted()).isZero();
    assertThat(result.updated()).isZero();
    assertThat(result.unchanged()).isEqualTo(core.entries().size());
    assertThat(snapshot()).isEqualTo(before);
  }

  @Test
  void upgradeUpdatesUntouchedRecordsAndSkipsTenantModifiedOnes() {
    PackageDocument security = byName("baseline-security");
    UUID itil = roleSysId(security, "itil");
    UUID admin = roleSysId(security, "admin");
    tenantJdbc.inTenant(
        T,
        j ->
            j.sql(
                    "UPDATE sys_user_role SET description = 'tenant custom', sys_updated_by = 'admin',"
                        + " sys_mod_count = sys_mod_count + 1 WHERE sys_id = ?")
                .param(itil)
                .update());

    List<PackageEntry> changed =
        security.entries().stream()
            .map(e -> {
              if (e.sysId().equals(itil) || e.sysId().equals(admin)) {
                ObjectNode p = e.payload().deepCopy();
                p.put("description", "description from v1.1");
                return new PackageEntry(e.table(), e.sysId(), e.action(), e.baseModCount(), p);
              }
              return e;
            })
            .toList();
    PackageApplyResult result =
        loader.apply(
            T,
            new PackageDocument(
                withChecksum(security, "sha256:security-v1.1").manifest(), changed));

    assertThat(result.updated()).isEqualTo(1);
    assertThat(result.skipped())
        .singleElement()
        .extracting(PackageApplyResult.Skipped::sysId)
        .isEqualTo(itil);
    tenantJdbc.inTenant(
        T,
        j -> {
          assertThat(description(j, itil)).isEqualTo("tenant custom");
          assertThat(description(j, admin)).isEqualTo("description from v1.1");
          assertThat(
                  j.sql("SELECT sys_mod_count FROM sys_user_role WHERE sys_id = ?")
                      .param(admin)
                      .query(Integer.class)
                      .single())
              .isEqualTo(1);
          return null;
        });
  }

  @Test
  void baselineRecordCannotBeDeleted() {
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                T, j -> j.sql("DELETE FROM sys_user_role WHERE name = 'itil'").update()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("protected record cannot be deleted");
  }

  @Test
  void nonProtectedRecordCanBeDeleted() {
    int deleted =
        tenantJdbc.inTenant(
            T,
            j -> {
              j.sql(
                      """
                      INSERT INTO sys_user_role (sys_id, sys_created_by, sys_updated_by, sys_scope, name)
                      SELECT ?, 'admin', 'admin', sys_id, 'custom_role' FROM sys_scope WHERE scope = 'global'
                      """)
                  .param(UUID.randomUUID())
                  .update();
              return j.sql("DELETE FROM sys_user_role WHERE name = 'custom_role'").update();
            });
    assertThat(deleted).isEqualTo(1);
  }

  @Test
  void provisioningUsesRecordEngineWithoutUpdateSetCapture() {
    tenantJdbc.inTenant(
        T,
        j -> {
          // baseline-security는 레코드 엔진 경로: 참조 순서(acl_role → role)를 엔진이 맞춘다
          assertThat(
                  j.sql("SELECT sys_created_by, sys_policy FROM sys_user_role WHERE name = 'admin'")
                      .query((rs, i) -> rs.getString(1) + "/" + rs.getString(2))
                      .single())
              .isEqualTo("system:package/protected");
          assertThat(j.sql("SELECT count(*) FROM sys_security_acl_role").query(Long.class).single())
              .isPositive();
          assertThat(j.sql("SELECT count(*) FROM sys_update_entry").query(Long.class).single())
              .isZero();
          assertThat(j.sql("SELECT count(*) FROM sys_update_version").query(Long.class).single())
              .isZero();
          return null;
        });
  }

  @Test
  void applicationPackageCreatesTableAndColumnThroughRuntimeDdl() {
    PackageDocument core = byName("baseline-core");
    ObjectNode table =
        core.entries().stream()
            .filter(e -> e.table().equals("sys_db_object"))
            .findFirst()
            .orElseThrow()
            .payload()
            .deepCopy();
    table
        .put("name", "c_pkg_app")
        .put("label", "Pkg App")
        .put("update_synch", false)
        .put("is_extendable", false)
        .putNull("super_class")
        .putNull("number_prefix");
    ObjectNode field =
        core.entries().stream()
            .filter(e -> e.table().equals("sys_dictionary"))
            .findFirst()
            .orElseThrow()
            .payload()
            .deepCopy();
    field
        .put("name", "c_pkg_app")
        .put("element", "c_note")
        .put("column_label", "Note")
        .put("internal_type", "string")
        .put("max_length", 100)
        .put("mandatory", false)
        .put("read_only", false)
        .put("unique", false)
        .put("display", false)
        .putNull("reference")
        .putNull("default_value");
    PackageDocument doc =
        new PackageDocument(
            new PackageManifest(
                "test-app", "global", "1.0.0", "application", List.of(), null, "sha256:app"),
            List.of(
                new PackageEntry(
                    "sys_dictionary", UUID.randomUUID(), "INSERT_OR_UPDATE", null, field),
                new PackageEntry(
                    "sys_db_object", UUID.randomUUID(), "INSERT_OR_UPDATE", null, table)));

    PackageApplyResult result = loader.apply(T, doc);

    assertThat(result.status()).isEqualTo(PackageApplyResult.Status.APPLIED);
    assertThat(result.inserted()).isEqualTo(2);
    tenantJdbc.inTenant(
        T,
        j -> {
          assertThat(
                  j.sql(
                          """
                          SELECT count(*) FROM information_schema.columns
                           WHERE table_schema = current_schema() AND table_name = 'c_pkg_app'
                             AND column_name = 'c_note'
                          """)
                      .query(Long.class)
                      .single())
              .isEqualTo(1);
          assertThat(j.sql("SELECT count(*) FROM sys_update_entry").query(Long.class).single())
              .isZero();
          return null;
        });
    // 다시 적용해도 바뀌는 것이 없다 (멱등)
    PackageApplyResult again = loader.apply(T, withChecksum(doc, "sha256:app2"));
    assertThat(again.inserted()).isZero();
    assertThat(again.updated()).isZero();
  }

  @Test
  void dictionaryEntryWithoutPhysicalColumnIsRejected() {
    PackageDocument core = byName("baseline-core");
    PackageEntry template =
        core.entries().stream()
            .filter(e -> e.table().equals("sys_dictionary"))
            .findFirst()
            .orElseThrow();
    ObjectNode p = template.payload().deepCopy();
    p.put("name", "task").put("element", "u_not_a_column");
    PackageDocument doc =
        new PackageDocument(
            new PackageManifest(
                // 부트스트랩 경로(baseline-core)는 런타임 DDL 없이 물리 스키마를 설명만 한다
                "baseline-core", "global", "1.0.0", "baseline", List.of(), null, "sha256:x"),
            List.of(
                new PackageEntry(
                    "sys_dictionary", UUID.randomUUID(), "INSERT_OR_UPDATE", null, p)));
    assertThatThrownBy(() -> loader.apply(T, doc))
        .isInstanceOf(PackageIntegrityException.class)
        .hasMessageContaining("P-02");
  }

  private PackageDocument byName(String name) {
    return catalog.ordered().stream()
        .filter(d -> d.manifest().name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static PackageDocument withChecksum(PackageDocument d, String checksum) {
    PackageManifest m = d.manifest();
    return new PackageDocument(
        new PackageManifest(
            m.name(), m.scope(), m.version(), m.type(), m.dependsOn(), m.createdOn(), checksum),
        d.entries());
  }

  private static UUID roleSysId(PackageDocument doc, String name) {
    return doc.entries().stream()
        .filter(e ->
            e.table().equals("sys_user_role") && name.equals(e.payload().path("name").asString()))
        .findFirst()
        .orElseThrow()
        .sysId();
  }

  private static String description(JdbcClient j, UUID id) {
    return j.sql("SELECT description FROM sys_user_role WHERE sys_id = ?")
        .param(id)
        .query(String.class)
        .single();
  }
}

package com.vulnops.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.AbstractIntegrationTest;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantProvisioningTests extends AbstractIntegrationTest {

  private static final TenantKey ACME = TenantKey.of("acme");

  @Autowired TenantProvisioner provisioner;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired JdbcClient jdbc;

  @BeforeAll
  void provisionAcme() {
    provisioner.provision(ACME, "Acme", "acme-admin-password");
  }

  @Test
  void defaultTenantIsProvisionedOnStartup() {
    assertThat(tenants.find(TenantKey.of(DEMO)))
        .get()
        .extracting(TenantRecord::status, TenantRecord::schemaName)
        .containsExactly(TenantStatus.ACTIVE, "t_demo");
  }

  @Test
  void schemaIsOwnedByTenantRole() {
    String owner =
        jdbc.sql("SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname = ?")
            .param(ACME.schemaName())
            .query(String.class)
            .single();
    assertThat(owner).isEqualTo(ACME.roleName());
    Boolean canLogin =
        jdbc.sql("SELECT rolcanlogin FROM pg_roles WHERE rolname = ?")
            .param(ACME.roleName())
            .query(Boolean.class)
            .single();
    assertThat(canLogin).isFalse();
  }

  @Test
  void coreTablesAndBaselineRecordsExist() {
    tenantJdbc.inTenant(
        ACME,
        j -> {
          assertThat(count(j, "SELECT count(*) FROM sys_db_object"))
              .isEqualTo(108); // +sys_login_log (P-17 M9),
          // +sys_request_category·_form·_question·sys_portal_link (P-15 §B·§C M9),
          // +sys_branding (P-15 M9), +sys_import_source·sys_transform_map 등 5개 (P-14
          // M9), +sys_ui_page (P-20
          // M9), +sys_work_calendar·sys_holiday 등 4개,
          // sys_sla·_record (P-16 M8.5a),
          // +sys_workflow_test (P-13 M8.4e-2a),
          // +sys_workflow_action·_version·_draft (M8.4d-4a),
          // +sys_workflow_task·sys_assignment_rule (P-13 M8.4c),
          // +sys_language·sys_ui_message·sys_documentation·sys_translated·
          // sys_translated_text (P-19 M7.5),
          // +sys_rest_test_collection·sys_rest_test·sys_rest_test_result (P-10 M7.4)
          // +sys_credential·sys_rest_message·sys_rest_message_fn·sys_remote_instance
          // (P-10 M7.3), +sys_user_session (P-04),
          // +sys_user_preference·sys_update_version (P-07,
          // 캡처), +sys_audit (P-11), +sys_script·sys_script_include·syslog (P-06),
          // +sys_remote_update_set·sys_remote_update_entry·sys_update_preview_problem·
          // sys_update_backout (P-07 이관), +sys_ui_view·sys_ui_form·sys_ui_list·sys_ui_list_user·
          // sys_app_application·sys_app_module·sys_ui_bookmark·sys_ui_navigator_history (P-08·P-09
          // M5.1), +sys_ui_policy·sys_ui_policy_action·sys_client_script·sys_ui_script (P-08 M5.2),
          // +sys_ws_definition·sys_ws_operation (P-10 M7.1), +sys_oauth_client·sys_api_log (P-10
          // M7.2), +sys_job·sysauto_script·sysauto_run·sysevent 3개 (P-12 M8.2),
          // +sys_approval_delegate (P-23 M8.3a 3단계), +sys_workflow·_version·_draft·_run·
          // _step_run (P-13 M8.4a)
          assertThat(
                  j.sql("SELECT name FROM sys_user_role ORDER BY name").query(String.class).list())
              .containsExactly(
                  "admin",
                  "import_admin",
                  "itil",
                  "rest_api_explorer",
                  "script_admin",
                  "security_admin",
                  "update_set_source",
                  "workflow_admin");
          assertThat(
                  j.sql("SELECT package FROM sys_package_history ORDER BY package")
                      .query(String.class)
                      .list())
              .containsExactly("baseline-core", "baseline-security", "baseline-system", "lang-ko");
          assertThat(
                  j.sql("SELECT prefix FROM sys_number WHERE category = 'task'")
                      .query(String.class)
                      .single())
              .isEqualTo("TSK");
          // baseline은 전부 protected + 패키지가 기록
          for (String table :
              List.of("sys_scope", "sys_db_object", "sys_dictionary", "sys_user_role")) {
            assertThat(
                    count(
                        j,
                        "SELECT count(*) FROM "
                            + table
                            + " WHERE sys_policy <> 'protected' OR sys_updated_by <> 'system:package'"))
                .as(table)
                .isZero();
          }
          assertThat(
                  j.sql("SELECT sys_update_name FROM sys_scope WHERE scope = 'global'")
                      .query(String.class)
                      .single())
              .startsWith("sys_scope_");
          return null;
        });
  }

  @Test
  void initialAdminHasArgon2HashAndAdminRole() {
    tenantJdbc.inTenant(
        ACME,
        j -> {
          String hash =
              j.sql("SELECT password_hash FROM sys_user WHERE user_name = 'admin'")
                  .query(String.class)
                  .single();
          assertThat(hash).startsWith("$argon2id$").doesNotContain("acme-admin-password");
          assertThat(
                  count(
                      j,
                      """
                      SELECT count(*) FROM sys_user_has_role hr
                        JOIN sys_user u ON u.sys_id = hr."user"
                        JOIN sys_user_role r ON r.sys_id = hr."role"
                       WHERE u.user_name = 'admin' AND r.name = 'admin'
                      """))
              .isEqualTo(1);
          return null;
        });
  }

  @Test
  void provisioningAnActiveTenantAgainIsRejected() {
    assertThatThrownBy(() -> provisioner.provision(ACME, "Acme", "acme-admin-password"))
        .isInstanceOf(TenantAlreadyExistsException.class);
  }

  private static long count(JdbcClient j, String sql) {
    return j.sql(sql).query(Long.class).single();
  }
}

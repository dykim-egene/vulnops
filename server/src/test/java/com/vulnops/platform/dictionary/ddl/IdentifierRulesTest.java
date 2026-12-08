package com.vulnops.platform.dictionary.ddl;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdentifierRulesTest {

  @Test
  void tableNamesFollowScopePrefix() {
    assertThat(IdentifierRules.tableNameError("c_asset", "global", false)).isNull();
    assertThat(IdentifierRules.tableNameError("x_vuln_finding", "x_vuln", false)).isNull();
    assertThat(IdentifierRules.tableNameError("x_vuln_finding", "global", false).english())
        .contains("c_");
    assertThat(IdentifierRules.tableNameError("c_asset", "x_vuln", false).english())
        .contains("x_vuln_");
    assertThat(IdentifierRules.tableNameError("c_", "global", false)).isNotNull();
    assertThat(IdentifierRules.tableNameError("sys_custom", "global", false).english())
        .contains("sys_");
    // system 컨텍스트(코어·패키지)는 접두어 규칙 없음
    assertThat(IdentifierRules.tableNameError("sys_custom", "global", true)).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"C_asset", "c-asset", "c_asset;drop", "1c", "c_\"x", "", "select", "table"})
  void rejectsMalformedOrReservedTableNames(String name) {
    assertThat(IdentifierRules.tableNameError(name, "global", true)).isNotNull();
  }

  @Test
  void tableNameLimitIsPostgresIdentifierLength() {
    assertThat(IdentifierRules.tableNameError("c_" + "a".repeat(61), "global", false)).isNull();
    assertThat(IdentifierRules.tableNameError("c_" + "a".repeat(62), "global", false)).isNotNull();
  }

  @Test
  void elementRules() {
    assertThat(IdentifierRules.elementError("hostname", false)).isNull();
    assertThat(IdentifierRules.elementError("order", false)).isNull(); // 필드는 항상 인용
    assertThat(IdentifierRules.elementError("sys_created_on", false)).isNotNull();
    assertThat(IdentifierRules.elementError("sys_created_on", true)).isNull();
    assertThat(IdentifierRules.elementError("sys_whatever", true)).isNotNull();
    assertThat(IdentifierRules.elementError("Host", false)).isNotNull();
    assertThat(IdentifierRules.elementError("a b", false)).isNotNull();
  }

  @Test
  void longObjectNamesAreHashedWithinLimit() {
    String name = IdentifierRules.objectName("c_" + "t".repeat(60), "c_" + "f".repeat(60), "uk");
    assertThat(name).hasSize(IdentifierRules.MAX_LENGTH);
    assertThat(IdentifierRules.objectName("c_t", "f", "uk")).isEqualTo("c_t_f_uk");
    assertThat(IdentifierRules.objectName("c_t", null, "protect_delete"))
        .isEqualTo("c_t_protect_delete");
  }
}

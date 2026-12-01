package com.vulnops.platform.dictionary.ddl;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.platform.dictionary.FieldType;
import org.junit.jupiter.api.Test;

class DdlGeneratorTest {

  @Test
  void createTableHasOnlyPrimaryKey() {
    assertThat(DdlGenerator.createTable("c_asset"))
        .isEqualTo("CREATE TABLE \"c_asset\" (\"sys_id\" uuid NOT NULL PRIMARY KEY)");
  }

  @Test
  void userColumnsAreNullableWithGlideTypes() {
    assertThat(DdlGenerator.addColumn("c_a", "host", FieldType.STRING, "varchar", 100))
        .isEqualTo("ALTER TABLE \"c_a\" ADD COLUMN \"host\" varchar(100)");
    assertThat(DdlGenerator.addColumn("c_a", "notes", FieldType.STRING, "text", null))
        .endsWith("\"notes\" text");
    assertThat(DdlGenerator.addColumn("c_a", "n", FieldType.STRING, "varchar", null))
        .endsWith("varchar(255)");
    assertThat(DdlGenerator.addColumn("c_a", "order", FieldType.INTEGER, "int4", null))
        .isEqualTo("ALTER TABLE \"c_a\" ADD COLUMN \"order\" integer");
    assertThat(DdlGenerator.addColumn("c_a", "owner", FieldType.UUID, "uuid", null))
        .endsWith("uuid");
    assertThat(DdlGenerator.addColumn("c_a", "data", FieldType.JSON, "jsonb", null))
        .endsWith("jsonb");
  }

  @Test
  void standardColumnsMatchCoreDefinitions() {
    assertThat(
            DdlGenerator.addColumn(
                "c_a", "sys_created_on", FieldType.DATE_TIME, "timestamptz", null))
        .endsWith("timestamptz NOT NULL DEFAULT now()");
    assertThat(DdlGenerator.addColumn("c_a", "sys_class_name", FieldType.STRING, "varchar", 80))
        .endsWith("varchar(80) DEFAULT 'c_a' NOT NULL");
    assertThat(DdlGenerator.addColumn("c_a", "sys_update_name", FieldType.STRING, "varchar", 250))
        .endsWith("GENERATED ALWAYS AS ('c_a_' || sys_id::text) STORED NOT NULL");
  }

  @Test
  void indexesAndTriggers() {
    assertThat(DdlGenerator.createIndex("c_a", "host", true))
        .isEqualTo("CREATE UNIQUE INDEX \"c_a_host_uk\" ON \"c_a\" (\"host\")");
    assertThat(DdlGenerator.dropUniqueIndex("c_a", "host"))
        .isEqualTo("DROP INDEX IF EXISTS \"c_a_host_uk\"");
    assertThat(DdlGenerator.protectDeleteTrigger("c_a"))
        .contains("\"c_a_protect_delete\"", "sys_prevent_protected_delete()");
    assertThat(DdlGenerator.widenVarchar("c_a", "host", 200))
        .isEqualTo("ALTER TABLE \"c_a\" ALTER COLUMN \"host\" TYPE varchar(200)");
  }
}

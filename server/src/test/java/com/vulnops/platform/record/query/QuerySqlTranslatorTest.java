package com.vulnops.platform.record.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 딕셔너리 픽스처로 SQL 변환 검사 (특정 앱 테이블에 의존하지 않음). */
class QuerySqlTranslatorTest {

  private static final TableMeta PERSON =
      table(
          "t_person",
          field("t_person", "sys_id", "GUID", FieldType.UUID, null),
          field("t_person", "name", "string", FieldType.STRING, null),
          field("t_person", "manager", "reference", FieldType.UUID, "t_person"),
          field("t_person", "secret", "password", FieldType.PASSWORD, null));
  private static final TableMeta ITEM =
      table(
          "t_item",
          field("t_item", "sys_id", "GUID", FieldType.UUID, null),
          field("t_item", "title", "string", FieldType.STRING, null),
          field("t_item", "score", "decimal", FieldType.DECIMAL, null),
          field("t_item", "count", "integer", FieldType.INTEGER, null),
          field("t_item", "done", "boolean", FieldType.BOOLEAN, null),
          field("t_item", "opened_at", "glide_date_time", FieldType.DATE_TIME, null),
          field("t_item", "owner", "reference", FieldType.UUID, "t_person"),
          field("t_item", "data", "json", FieldType.JSON, null));
  private static final Map<String, TableMeta> TABLES = Map.of("t_person", PERSON, "t_item", ITEM);

  private QuerySqlTranslator translator() {
    return new QuerySqlTranslator(ITEM, TABLES::get);
  }

  @Test
  void bindsValuesAndQuotesIdentifiers() {
    QuerySqlTranslator t = translator();
    String where = t.where(EncodedQuery.parse("title=a'b^count>=3^ORscore<1.5"));
    assertThat(where).isEqualTo("(t0.\"title\" = ? AND (t0.\"count\" >= ? OR t0.\"score\" < ?))");
    assertThat(t.params()).containsExactly("a'b", 3, new BigDecimal("1.5"));
  }

  @Test
  void nqGroupsAreOredAndInListExpands() {
    QuerySqlTranslator t = translator();
    String where = t.where(EncodedQuery.parse("countIN1,2,3^NQtitleISEMPTY"));
    assertThat(where)
        .isEqualTo(
            "((t0.\"count\" IN (?, ?, ?)) OR ((t0.\"title\" IS NULL OR t0.\"title\" = '')))");
    assertThat(t.params()).containsExactly(1, 2, 3);
  }

  @Test
  void likeEscapesWildcards() {
    QuerySqlTranslator t = translator();
    assertThat(t.where(EncodedQuery.parse("titleLIKE50%_off")))
        .isEqualTo("(t0.\"title\" ILIKE ? ESCAPE '\\')");
    assertThat(t.params()).containsExactly("%50\\%\\_off%");
  }

  @Test
  void dotWalkAddsLeftJoinsOncePerPath() {
    QuerySqlTranslator t = translator();
    String where =
        t.where(EncodedQuery.parse("owner.name=kim^owner.manager.name=lee^owner.nameSTARTSWITHk"));
    assertThat(t.joins())
        .isEqualTo(
            " LEFT JOIN \"t_person\" t1 ON t1.\"sys_id\" = t0.\"owner\""
                + " LEFT JOIN \"t_person\" t2 ON t2.\"sys_id\" = t1.\"manager\"");
    assertThat(where).contains("t1.\"name\" = ?", "t2.\"name\" = ?");
  }

  @Test
  void orderByAlwaysEndsWithSysId() {
    QuerySqlTranslator t = translator();
    assertThat(t.orderBy(EncodedQuery.parse("ORDERBYDESCopened_at^ORDERBYowner.name")))
        .isEqualTo("t0.\"opened_at\" DESC, t1.\"name\" ASC, t0.\"sys_id\"");
  }

  @Test
  void convertsTypedValues() {
    QuerySqlTranslator t = translator();
    UUID id = UUID.randomUUID();
    t.where(
        EncodedQuery.parse(
            "owner="
                + id
                + "^done=true^opened_atBETWEEN2026-01-01T09:00:00+09:00@2026-01-02T00:00:00Z"));
    assertThat(t.params())
        .containsExactly(
            id,
            true,
            OffsetDateTime.parse("2026-01-01T00:00:00Z"),
            OffsetDateTime.parse("2026-01-02T00:00:00Z"));
  }

  @Test
  void rejectsUnknownSecretAndMistypedFields() {
    for (String q :
        List.of(
            "nosuch=1",
            "owner.secret=x",
            "title.name=x",
            "count=abc",
            "doneLIKEx",
            "done>true",
            "dataLIKEx",
            "count<",
            "owner.nosuch=1",
            "titleSAMEAScount",
            "ORDERBYdata")) {
      assertThatThrownBy(
              () -> {
                QuerySqlTranslator t = translator();
                EncodedQuery parsed = EncodedQuery.parse(q);
                t.where(parsed);
                t.orderBy(parsed);
              })
          .as(q)
          .isInstanceOfSatisfying(
              ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_QUERY"));
    }
  }

  private static TableMeta table(String name, FieldMeta... fields) {
    Map<String, FieldMeta> map = new LinkedHashMap<>();
    for (FieldMeta f : fields) {
      map.put(f.element(), f);
    }
    return new TableMeta(UUID.randomUUID(), name, name, null, false, null, false, map);
  }

  private static FieldMeta field(
      String table, String element, String internalType, FieldType type, String reference) {
    return new FieldMeta(
        table,
        element,
        element,
        internalType,
        type,
        type == FieldType.STRING ? 100 : null,
        reference,
        false,
        false,
        false,
        false,
        null,
        true,
        false);
  }
}

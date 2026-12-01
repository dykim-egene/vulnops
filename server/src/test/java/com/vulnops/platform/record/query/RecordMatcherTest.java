package com.vulnops.platform.record.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordData;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P-05 §4 메모리 평가기: SQL 변환기와 같은 의미 (NULL, 대소문자 무시 패턴, dot-walk). */
class RecordMatcherTest {

  private static final UUID ALICE = UUID.randomUUID();
  private static final UUID GROUP = UUID.randomUUID();

  private final TableMeta user =
      table(
          "c_user",
          field("c_user", "name", "string", FieldType.STRING, null),
          field("c_user", "group", "reference", FieldType.UUID, "c_group"));
  private final TableMeta group =
      table("c_group", field("c_group", "name", "string", FieldType.STRING, null));
  private final TableMeta item =
      table(
          "c_item",
          field("c_item", "title", "string", FieldType.STRING, null),
          field("c_item", "alt", "string", FieldType.STRING, null),
          field("c_item", "qty", "integer", FieldType.INTEGER, null),
          field("c_item", "price", "decimal", FieldType.DECIMAL, null),
          field("c_item", "due", "glide_date_time", FieldType.DATE_TIME, null),
          field("c_item", "active", "boolean", FieldType.BOOLEAN, null),
          field("c_item", "owner", "reference", FieldType.UUID, "c_user"),
          field("c_item", "payload", "json", FieldType.JSON, null));

  private final Map<String, TableMeta> tables =
      Map.of("c_user", user, "c_group", group, "c_item", item);
  private final Map<UUID, RecordData> store = new HashMap<>();
  private final AtomicInteger lookups = new AtomicInteger();
  private final RecordMatcher matcher =
      new RecordMatcher(
          tables::get,
          (t, id) -> {
            lookups.incrementAndGet();
            return Optional.ofNullable(store.get(id));
          });

  private final RecordData row =
      record(
          "c_item",
          Map.of(
              "title",
              "Server Patch",
              "alt",
              "server patch",
              "qty",
              5,
              "price",
              new BigDecimal("10.50"),
              "due",
              OffsetDateTime.parse("2026-12-01T00:00:00Z"),
              "active",
              true,
              "owner",
              ALICE));

  {
    store.put(ALICE, record("c_user", Map.of("name", "Alice", "group", GROUP)));
    store.put(GROUP, record("c_group", Map.of("name", "Ops")));
  }

  @Test
  void comparesTypedValuesLikeSql() {
    assertThat(m("qty=5")).isTrue();
    assertThat(m("qty!=5")).isFalse();
    assertThat(m("qty>4^qty<=5")).isTrue();
    assertThat(m("price=10.5")).isTrue();
    assertThat(m("qtyIN1,5,9")).isTrue();
    assertThat(m("qtyNOT IN1,9")).isTrue();
    assertThat(m("qtyBETWEEN5@6")).isTrue();
    assertThat(m("due>2026-11-30T23:00:00Z")).isTrue();
    assertThat(m("active=true")).isTrue();
    assertThat(m("owner=" + ALICE)).isTrue();
  }

  @Test
  void nullBehavesLikeSql() {
    RecordData empty = record("c_item", Map.of());
    assertThat(matcher.matches(item, empty, q("qty>1"))).isFalse();
    assertThat(matcher.matches(item, empty, q("qty<1"))).isFalse();
    assertThat(matcher.matches(item, empty, q("qty!=1"))).isTrue();
    assertThat(matcher.matches(item, empty, q("qtyNOT IN1"))).isTrue();
    assertThat(matcher.matches(item, empty, q("titleISEMPTY"))).isTrue();
    assertThat(matcher.matches(item, empty, q("title="))).isTrue();
    assertThat(matcher.matches(item, empty, q("titleNOT LIKEx"))).isTrue();
  }

  @Test
  void patternsAreCaseInsensitiveAndEqualsIsNot() {
    assertThat(m("titleSTARTSWITHserver")).isTrue();
    assertThat(m("titleENDSWITHPATCH")).isTrue();
    assertThat(m("titleLIKEr pa")).isTrue();
    assertThat(m("titleNOT LIKEr pa")).isFalse();
    assertThat(m("title=server patch")).isFalse();
    assertThat(m("titleSAMEASalt")).isFalse();
    assertThat(m("titleNSAMEASalt")).isTrue();
  }

  @Test
  void orAndGroupsCombine() {
    assertThat(m("qty=1^ORqty=5^active=true")).isTrue();
    assertThat(m("qty=1^NQactive=true")).isTrue();
    assertThat(m("qty=1^NQactive=false")).isFalse();
    assertThat(m("")).isTrue();
  }

  @Test
  void dotWalkLooksUpReferencesOnce() {
    assertThat(m("owner.name=Alice^owner.group.name=Ops")).isTrue();
    assertThat(m("owner.group.name=Dev")).isFalse();
    assertThat(lookups.get()).isEqualTo(2);
    RecordData orphan = record("c_item", Map.of("owner", UUID.randomUUID()));
    assertThat(matcher.matches(item, orphan, q("owner.nameISEMPTY"))).isTrue();
  }

  @Test
  void rejectsInvalidFieldsAndOperators() {
    assertThatThrownBy(() -> m("nope=1")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> m("activeLIKEx")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> m("qty>abc")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> m("payload=1")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> m("title.name=x")).isInstanceOf(ApiException.class);
  }

  private boolean m(String query) {
    return matcher.matches(item, row, q(query));
  }

  private static EncodedQuery q(String query) {
    return EncodedQuery.parse(query);
  }

  private static RecordData record(String table, Map<String, Object> values) {
    Map<String, Object> v = new LinkedHashMap<>(values);
    v.putIfAbsent("sys_id", UUID.randomUUID());
    return new RecordData(table, v);
  }

  private static FieldMeta field(
      String table, String element, String internalType, FieldType type, String reference) {
    return new FieldMeta(
        table,
        element,
        element,
        internalType,
        type,
        null,
        reference,
        false,
        false,
        false,
        false,
        null,
        true,
        null);
  }

  private static TableMeta table(String name, FieldMeta... fields) {
    Map<String, FieldMeta> map = new LinkedHashMap<>();
    map.put("sys_id", field(name, "sys_id", "GUID", FieldType.UUID, null));
    for (FieldMeta f : fields) {
      map.put(f.element(), f);
    }
    return new TableMeta(UUID.randomUUID(), name, name, null, false, null, false, map);
  }
}

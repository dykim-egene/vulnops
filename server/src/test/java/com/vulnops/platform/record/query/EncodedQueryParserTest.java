package com.vulnops.platform.record.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import com.vulnops.platform.record.query.EncodedQuery.Condition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class EncodedQueryParserTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "state=1|state|EQ|1",
        "state!=1|state|NE|1",
        "priority<3|priority|LT|3",
        "priority<=3|priority|LE|3",
        "priority>3|priority|GT|3",
        "priority>=3|priority|GE|3",
        "stateIN1,2|state|IN|1,2",
        "stateNOT IN1,2|state|NOT_IN|1,2",
        "nameSTARTSWITHab|name|STARTSWITH|ab",
        "nameENDSWITHab|name|ENDSWITH|ab",
        "nameLIKEab|name|LIKE|ab",
        "nameNOT LIKEab|name|NOT_LIKE|ab",
        "nameISEMPTY|name|ISEMPTY|''",
        "nameISNOTEMPTY|name|ISNOTEMPTY|''",
        "opened_atBETWEEN2026-01-01T00:00:00Z@2026-02-01T00:00:00Z|opened_at|BETWEEN|2026-01-01T00:00:00Z@2026-02-01T00:00:00Z",
        "opened_bySAMEASassigned_to|opened_by|SAMEAS|assigned_to",
        "opened_byNSAMEASassigned_to|opened_by|NSAMEAS|assigned_to",
        "nameANYTHING|name|ANYTHING|''",
        "assigned_to.user_name=admin|assigned_to.user_name|EQ|admin",
        "name=|name|EQ|''"
      })
  void parsesEachOperator(String query, String field, Operator op, String value) {
    EncodedQuery q = EncodedQuery.parse(query);
    Condition c = q.groups().getFirst().clauses().getFirst().conditions().getFirst();
    assertThat(c).isEqualTo(new Condition(field, op, value));
    assertThat(q.toString()).isEqualTo(query);
  }

  @Test
  void orBindsToPreviousConditionAndNqStartsNewGroup() {
    EncodedQuery q = EncodedQuery.parse("a=1^ORb=2^c=3^NQd=4^ORDERBYDESCnumber^ORDERBYname");
    assertThat(q.groups()).hasSize(2);
    assertThat(q.groups().get(0).clauses()).hasSize(2);
    assertThat(q.groups().get(0).clauses().get(0).conditions()).hasSize(2);
    assertThat(q.groups().get(1).clauses().getFirst().conditions().getFirst().field())
        .isEqualTo("d");
    assertThat(q.orderBy())
        .containsExactly(
            new EncodedQuery.Order("number", true), new EncodedQuery.Order("name", false));
    assertThat(q.toString()).isEqualTo("a=1^ORb=2^c=3^NQd=4^ORDERBYDESCnumber^ORDERBYname");
  }

  @Test
  void doubledCaretIsLiteralCaret() {
    EncodedQuery q = EncodedQuery.parse("name=a^^b^state=1");
    assertThat(q.groups().getFirst().clauses().getFirst().conditions().getFirst().value())
        .isEqualTo("a^b");
    assertThat(q.groups().getFirst().clauses()).hasSize(2);
    assertThat(q.toString()).isEqualTo("name=a^^b^state=1");
  }

  @Test
  void emptyQueryHasNoConditions() {
    assertThat(EncodedQuery.parse(null).groups()).isEmpty();
    assertThat(EncodedQuery.parse("  ").groups()).isEmpty();
    assertThat(EncodedQuery.parse("ORDERBYname").groups()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "name~=x",
        "name LIKE x",
        "Name=x",
        "=x",
        "sys_id;drop table x=1",
        "nameISEMPTYx",
        "a.b.c.d.e=1",
        "ORb=1",
        "a=1^OR",
        "opened_atBETWEEN2026",
        "ORDERBYname;drop",
        "ORDERBY",
        "name\"=x"
      })
  void rejectsInvalidSyntax(String query) {
    assertThatThrownBy(() -> EncodedQuery.parse(query))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_QUERY"));
  }

  @Test
  void rejectsTooManyConditions() {
    String q = "a=1^".repeat(101);
    assertThatThrownBy(() -> EncodedQuery.parse(q)).isInstanceOf(ApiException.class);
  }
}

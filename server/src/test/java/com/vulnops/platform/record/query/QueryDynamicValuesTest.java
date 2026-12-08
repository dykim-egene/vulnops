package com.vulnops.platform.record.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QueryDynamicValuesTest {

  private static final UUID USER = UUID.fromString("01a22bc4-4c1b-7853-941c-8e739c88229b");
  private static final Instant NOW = Instant.parse("2026-12-04T09:00:00.123Z");

  @Test
  void replacesAllowedTokens() {
    assertThat(
            QueryDynamicValues.resolve(
                "assigned_to=javascript:gs.getUserID()^due_date<javascript:gs.nowDateTime()",
                USER,
                NOW))
        .isEqualTo("assigned_to=" + USER + "^due_date<2026-12-04T09:00:00Z");
  }

  @Test
  void keepsSecondsWhenZeroAndHandlesMissingUser() {
    assertThat(
            QueryDynamicValues.resolve(
                "assigned_to=javascript:gs.getUserID()",
                null,
                Instant.parse("2026-12-04T09:00:00Z")))
        .isEqualTo("assigned_to=00000000-0000-0000-0000-000000000000");
    assertThat(
            QueryDynamicValues.resolve(
                "x<javascript:gs.nowDateTime()", USER, Instant.parse("2026-12-04T09:00:00Z")))
        .isEqualTo("x<2026-12-04T09:00:00Z");
  }

  @Test
  void passesThroughQueriesWithoutTokens() {
    assertThat(QueryDynamicValues.resolve(null, USER, NOW)).isNull();
    assertThat(QueryDynamicValues.resolve("active=true", USER, NOW)).isEqualTo("active=true");
  }

  @Test
  void rejectsOtherJavascript() {
    assertThatThrownBy(
            () -> QueryDynamicValues.resolve("name=javascript:gs.getUserName()", USER, NOW))
        .isInstanceOf(ApiException.class)
        .hasMessageContaining("Only gs.getUserID() and gs.nowDateTime()");
  }
}

package com.vulnops.platform.approval;

import static com.vulnops.platform.approval.ApprovalRules.Outcome.APPROVED;
import static com.vulnops.platform.approval.ApprovalRules.Outcome.PENDING;
import static com.vulnops.platform.approval.ApprovalRules.Outcome.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApprovalRulesTest {

  @Test
  void requiredPeopleStayWithinTheStep() {
    assertThat(ApprovalRules.required("one", null, 5)).isEqualTo(1);
    assertThat(ApprovalRules.required("all", null, 5)).isEqualTo(5);
    assertThat(ApprovalRules.required("count", 9, 3)).isEqualTo(3);
    assertThat(ApprovalRules.required("percent", 50, 5)).isEqualTo(3);
    assertThat(ApprovalRules.required("percent", 1, 5)).isEqualTo(1);
  }

  @Test
  void rejectRules() {
    assertThat(ApprovalRules.evaluate("percent", 60, "any", 5, 2, 0)).isEqualTo(PENDING);
    assertThat(ApprovalRules.evaluate("percent", 60, "any", 5, 3, 1)).isEqualTo(APPROVED);
    assertThat(ApprovalRules.evaluate("percent", 60, "any", 5, 2, 1)).isEqualTo(REJECTED);
    assertThat(ApprovalRules.evaluate("percent", 60, "impossible", 5, 2, 2)).isEqualTo(PENDING);
    assertThat(ApprovalRules.evaluate("percent", 60, "impossible", 5, 1, 3)).isEqualTo(REJECTED);
    assertThat(ApprovalRules.evaluate("all", null, "impossible", 2, 1, 1)).isEqualTo(REJECTED);
  }
}

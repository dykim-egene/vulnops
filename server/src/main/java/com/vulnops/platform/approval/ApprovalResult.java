package com.vulnops.platform.approval;

import java.util.UUID;

/**
 * 결재 결과 (P-23 §6)
 *
 * @param state {@code approved} / {@code rejected} / {@code withdrawn} / {@code cancelled}
 * @param sourceRef 요청할 때 넘긴 받는 쪽의 식별자 (예: 워크플로우 실행)
 * @param lastApprover 마지막으로 결정한 사람 (회수·취소는 null)
 * @param comments 마지막 결정의 의견
 */
public record ApprovalResult(
    UUID request,
    String number,
    String state,
    String tableName,
    UUID document,
    UUID sourceRef,
    UUID lastApprover,
    String comments) {}

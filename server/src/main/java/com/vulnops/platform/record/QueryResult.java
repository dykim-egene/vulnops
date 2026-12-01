package com.vulnops.platform.record;

import java.util.List;

/** 목록 조회 결과. totalCount는 limit/offset과 무관한 전체 건수. */
/**
 * @param removedBySecurity script ACL 행 단위 판정으로 뺀 행 수 (헤더 {@code X-Rows-Removed-By-Security}, P-05
 *     §3.5)
 */
public record QueryResult(List<RecordData> rows, long totalCount, int removedBySecurity) {

  public QueryResult(List<RecordData> rows, long totalCount) {
    this(rows, totalCount, 0);
  }
}

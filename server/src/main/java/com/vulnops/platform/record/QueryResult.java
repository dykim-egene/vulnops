package com.vulnops.platform.record;

import java.util.List;

/** 목록 조회 결과. totalCount는 limit/offset과 무관한 전체 건수. */
public record QueryResult(List<RecordData> rows, long totalCount) {}

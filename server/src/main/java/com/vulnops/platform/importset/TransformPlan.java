package com.vulnops.platform.importset;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 실행할 때 읽은 가져오기 정의 (P-14 §3.2·§3.3). 한 묶음 안에서 같은 정의를 쓴다.
 *
 * @param scope 정의의 스코프 이름 (스크립트의 {@code include()})
 */
record TransformPlan(UUID source, String scope, List<MapPlan> maps) {

  /**
   * @param matchFilter 일치 키에 더하는 조건 (Encoded Query, 없으면 null)
   */
  record MapPlan(
      UUID sysId,
      String name,
      TableMeta table,
      String matchFilter,
      boolean updateOnMatch,
      boolean insertOnNoMatch,
      boolean errorOnEmptyKey,
      String beforeScript,
      List<EntryPlan> entries) {

    boolean hasKey() {
      return entries.stream().anyMatch(EntryPlan::matchKey);
    }
  }

  enum From {
    COLUMN,
    CONSTANT,
    SCRIPT
  }

  enum Empty {
    IGNORE,
    CLEAR,
    ERROR
  }

  /**
   * @param lookup 참조 필드일 때 참조 테이블에서 찾을 필드 (null이면 sys_id)
   * @param dateFormat null이면 ISO-8601
   * @param zone 시간대가 없는 날짜·시각의 시간대
   */
  record EntryPlan(
      UUID sysId,
      FieldMeta field,
      From from,
      String column,
      String constant,
      String script,
      boolean matchKey,
      boolean onInsert,
      boolean onUpdate,
      Empty onEmpty,
      Map<String, String> valueMap,
      TableMeta referenceTable,
      FieldMeta lookup,
      boolean errorOnInvalid,
      DateTimeFormatter dateFormat,
      ZoneId zone,
      boolean truncate,
      List<String> choices) {}
}

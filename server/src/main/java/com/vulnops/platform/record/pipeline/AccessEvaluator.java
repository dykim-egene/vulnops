package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.Collection;
import java.util.List;

/** 쓰기 경로 1단계·읽기 경로의 ACL 판단 (P-05 §7). system 컨텍스트는 항상 허용한다. 구현: {@code AclEngine}. */
public interface AccessEvaluator {

  /** record ACL. record는 create면 입력값(기본값 적용 후), 그 외 저장된 레코드. */
  boolean checkRecord(RecordContext ctx, TableMeta table, Operation operation, RecordData record);

  /**
   * field ACL (create·write). 표준 컬럼은 검사하지 않는다.
   *
   * @param record create면 입력값, write면 변경 전 저장 레코드
   * @return 거부된 필드 element (없으면 빈 목록)
   */
  List<String> checkFields(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData record,
      Collection<String> fields);

  /** field read ACL: 행마다 읽을 수 없는 필드를 레코드에서 제거한다. */
  void removeUnreadableFields(RecordContext ctx, TableMeta table, List<RecordData> rows);

  /** 목록 read의 레코드 필터 (P-05 §3.5) */
  ReadFilter readFilter(RecordContext ctx, TableMeta table);

  /** 쿼리 조건·정렬에 쓸 수 있는 필드 경로인지. 경로의 각 단계 필드에 조건 없이 통과하는 read 규칙이 있어야 한다 (P-05 결정 로그). */
  boolean canQueryField(RecordContext ctx, TableMeta table, String path);

  /**
   * @param condition {@link Kind#CONDITION}일 때 SQL WHERE에 AND로 붙일 조건 (규칙 condition들의 OR)
   */
  record ReadFilter(Kind kind, EncodedQuery condition) {

    public static final ReadFilter ALL = new ReadFilter(Kind.ALL, null);
    public static final ReadFilter NONE = new ReadFilter(Kind.NONE, null);

    public enum Kind {
      /** 모든 행 허용 */
      ALL,
      /** condition을 만족하는 행만 */
      CONDITION,
      /** 빈 결과 (403 아님) */
      NONE,
      /**
       * script 규칙이 섞임 (P-05 §3.5, P-06): SQL로 거르지 않고 조회한 행마다 {@link #checkRecord}로 판정해 뺀다. 총건수는
       * 실제보다 클 수 있다
       */
      ROW_CHECK
    }

    public static final ReadFilter ROW = new ReadFilter(Kind.ROW_CHECK, null);
  }
}

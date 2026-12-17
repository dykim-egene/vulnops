package com.vulnops.platform.importset;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.SysIds;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 임시 행 저장 (P-14 §3.5). 최대 50,000행이고 업무 데이터가 아니라서 레코드 엔진을 거치지 않고 고정 SQL로 묶어 쓴다. 테넌트 트랜잭션 안에서만 부른다.
 */
@Component
class ImportRowStore {

  static final String TABLE = "sys_import_row";

  private static final int BATCH = 1000;
  private static final int MAX_ERROR = 1000;

  private static final String INSERT =
      """
      INSERT INTO "sys_import_row" ("sys_id", "sys_created_by", "sys_updated_by", "import_set",
        "sequence", "row_number", "data", "state", "error")
      VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)
      """;

  private final JdbcTemplate jdbc;
  private final MessageResolver messages;

  ImportRowStore(JdbcTemplate jdbc, MessageResolver messages) {
    this.jdbc = jdbc;
    this.messages = messages;
  }

  /** {@code sequence}는 1부터. 나눈 행은 {@code row_number}가 같으므로 순서는 {@code sequence}로 정한다 */
  void insert(UUID importSet, String actor, List<ParsedRow> rows) {
    int[] sequence = {0};
    jdbc.batchUpdate(
        INSERT,
        rows,
        BATCH,
        (ps, r) -> {
          ps.setObject(1, SysIds.newId());
          ps.setString(2, actor);
          ps.setString(3, actor);
          ps.setObject(4, importSet);
          ps.setInt(5, ++sequence[0]);
          ps.setInt(6, r.number());
          ps.setString(7, new String(r.json(), StandardCharsets.UTF_8));
          ps.setString(8, r.error() == null ? "pending" : "error");
          ps.setString(9, r.error() == null ? null : truncate(messages.resolve(r.error())));
        });
  }

  /** 미리 실행·묶음이 읽는 행 */
  record PendingRow(
      UUID sysId,
      int sequence,
      int rowNumber,
      String state,
      String data,
      String error,
      boolean parseError) {}

  /** 묶음의 아직 처리하지 않은 행 */
  List<PendingRow> pending(UUID importSet, int from, int to) {
    return jdbc.query(
        """
        SELECT "sys_id", "sequence", "row_number", "state", "data"::text AS data, "error",
               "results" IS NULL AS parse_error
          FROM "sys_import_row"
         WHERE "import_set" = ? AND "sequence" BETWEEN ? AND ? AND "state" = 'pending'
         ORDER BY "sequence"
        """,
        ImportRowStore::row,
        importSet,
        from,
        to);
  }

  /**
   * 미리 실행할 행: 고른 순번, 없으면 앞에서부터
   *
   * @param sequences 비어 있으면 앞에서부터 {@code limit}개
   */
  List<PendingRow> rows(UUID importSet, List<Integer> sequences, int limit) {
    if (sequences.isEmpty()) {
      return jdbc.query(
          """
          SELECT "sys_id", "sequence", "row_number", "state", "data"::text AS data, "error",
                 ("state" = 'error' AND "results" IS NULL) AS parse_error
            FROM "sys_import_row" WHERE "import_set" = ? ORDER BY "sequence" LIMIT ?
          """,
          ImportRowStore::row,
          importSet,
          limit);
    }
    return jdbc.query(
        """
        SELECT "sys_id", "sequence", "row_number", "state", "data"::text AS data, "error",
               ("state" = 'error' AND "results" IS NULL) AS parse_error
          FROM "sys_import_row" WHERE "import_set" = ? AND "sequence" = ANY (?)
         ORDER BY "sequence" LIMIT ?
        """,
        ImportRowStore::row,
        importSet,
        sequences.toArray(Integer[]::new),
        limit);
  }

  private static PendingRow row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
    return new PendingRow(
        rs.getObject("sys_id", UUID.class),
        rs.getInt("sequence"),
        rs.getInt("row_number"),
        rs.getString("state"),
        rs.getString("data"),
        rs.getString("error"),
        rs.getBoolean("parse_error"));
  }

  /** 아직 처리하지 않은 행의 순번 (실행할 때 묶음을 나눈다) */
  List<Integer> pendingSequences(UUID importSet) {
    return jdbc.queryForList(
        "SELECT \"sequence\" FROM \"sys_import_row\" WHERE \"import_set\" = ? AND \"state\" = 'pending' ORDER BY \"sequence\"",
        Integer.class,
        importSet);
  }

  /** 변환 오류였던 행을 다시 처리하도록 되돌린다. 파일 해석 오류 행({@code results}가 없음)은 다시 처리해도 같으므로 두지 않는다 */
  int resetErrors(UUID importSet) {
    return jdbc.update(
        """
        UPDATE "sys_import_row"
           SET "state" = 'pending', "results" = NULL, "error" = NULL,
               "sys_updated_on" = now(), "sys_mod_count" = "sys_mod_count" + 1
         WHERE "import_set" = ? AND "state" = 'error' AND "results" IS NOT NULL
        """,
        importSet);
  }

  /** 처리 결과. 오류 행도 {@code results}를 남겨 파일 해석 오류 행과 구분한다 */
  void saveResults(String actor, List<Result> results) {
    jdbc.batchUpdate(
        """
        UPDATE "sys_import_row"
           SET "state" = ?, "results" = ?::jsonb, "error" = ?, "sys_updated_by" = ?,
               "sys_updated_on" = now(), "sys_mod_count" = "sys_mod_count" + 1
         WHERE "sys_id" = ?
        """,
        results,
        BATCH,
        (ps, r) -> {
          ps.setString(1, r.state());
          ps.setString(2, r.results());
          ps.setString(3, r.error() == null ? null : truncate(r.error()));
          ps.setString(4, actor);
          ps.setObject(5, r.sysId());
        });
  }

  record Result(UUID sysId, String state, String results, String error) {}

  long count(UUID importSet, String state) {
    Long n =
        jdbc.queryForObject(
            "SELECT count(*) FROM \"sys_import_row\" WHERE \"import_set\" = ? AND \"state\" = ?",
            Long.class,
            importSet,
            state);
    return n == null ? 0 : n;
  }

  private static String truncate(String s) {
    return s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR);
  }
}

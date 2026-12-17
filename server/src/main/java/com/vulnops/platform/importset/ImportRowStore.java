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

  private static String truncate(String s) {
    return s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR);
  }
}

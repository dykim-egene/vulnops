package com.vulnops.platform.record;

import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.TableMeta;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 자동번호 (P-02 §8). {@code sys_number}(규칙, 메타데이터) + {@code sys_number_counter}(현재 값, 운영 데이터)를 원자적으로
 * 증가. 상속 테이블의 조상 규칙 사용은 P-02(M2 3단계)에서 추가한다.
 */
@Component
public class RecordNumbering {

  public Optional<String> next(JdbcClient jdbc, TableMeta table) {
    Optional<Rule> rule = Optional.empty();
    String category = null;
    for (String t : table.hierarchy().reversed()) {
      rule =
          jdbc.sql("SELECT prefix, maximum_digits FROM sys_number WHERE category = ?")
              .param(t)
              .query((rs, i) -> new Rule(rs.getString("prefix"), rs.getInt("maximum_digits")))
              .optional();
      if (rule.isPresent()) {
        category = t;
        break;
      }
    }
    if (rule.isEmpty()) {
      return Optional.empty();
    }
    long number =
        jdbc.sql(
                """
                INSERT INTO sys_number_counter
                  (sys_id, sys_created_by, sys_updated_by, category, number)
                VALUES (?, 'system', 'system', ?, 1)
                ON CONFLICT (category) DO UPDATE
                  SET number = sys_number_counter.number + 1, sys_updated_on = now()
                RETURNING number
                """)
            .param(SysIds.newId())
            .param(category)
            .query(Long.class)
            .single();
    Rule r = rule.get();
    String digits = String.valueOf(number);
    if (digits.length() < r.digits()) {
      digits = "0".repeat(r.digits() - digits.length()) + digits;
    }
    return Optional.of(r.prefix() + digits);
  }

  private record Rule(String prefix, int digits) {}
}

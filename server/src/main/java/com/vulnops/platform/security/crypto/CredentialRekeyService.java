package com.vulnops.platform.security.crypto;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 마스터 키 교체 후 테넌트의 모든 {@code password2} 값을 활성 키로 다시 암호화한다 (P-10 §6.2). 암호문은 레코드 엔진 내부 API({@link
 * RecordService#encryptedValues})로 읽고, 쓰기는 레코드 엔진 system 컨텍스트(감사 마스킹)다. 복호화·저장에 실패한 값은 건너뛰고 개수만 센다
 * (failed가 0이 될 때까지 다시 실행).
 */
@Service
public class CredentialRekeyService {

  private final RecordService records;
  private final FieldCipher cipher;

  public CredentialRekeyService(RecordService records, FieldCipher cipher) {
    this.records = records;
    this.cipher = cipher;
  }

  public record Result(int rekeyed, int unchanged, int failed) {}

  public Result rekey(TenantKey tenant, String actor) {
    RecordContext system = RecordContext.system(tenant, actor);
    List<RecordData> fields =
        records
            .query(
                system,
                "sys_dictionary",
                EncodedQuery.parse("internal_type=password2^active=true^ORDERBYname"),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    int rekeyed = 0;
    int unchanged = 0;
    int failed = 0;
    for (RecordData f : fields) {
      String table = (String) f.get("name");
      String column = (String) f.get("element");
      // 상속 테이블에도 같은 딕셔너리 행이 보이지 않도록 필드를 소유한 테이블 기준으로만 처리한다
      if (table == null
          || column == null
          || records
              .table(system, table)
              .field(column)
              .filter(m -> m.table().equals(table))
              .isEmpty()) {
        continue;
      }
      List<RecordService.EncryptedValue> values;
      try {
        values = records.encryptedValues(system, table, column);
      } catch (RuntimeException e) {
        continue; // 딕셔너리와 물리 스키마가 어긋난 필드 — 정합성 테스트 대상
      }
      for (RecordService.EncryptedValue s : values) {
        try {
          if (!cipher.needsRekey(s.stored())) {
            unchanged++;
            continue;
          }
          String plain =
              cipher.decrypt(
                  new FieldCipher.Location(tenant, table, s.sysId(), column), s.stored());
          records.update(system, table, s.sysId(), Map.of(column, plain), null, false);
          rekeyed++;
        } catch (RuntimeException e) {
          // 복호화 실패·검증 오류·동시 수정 충돌 등은 그 레코드만 건너뛴다. 다시 실행하면 남은 값만 처리한다 (멱등)
          failed++;
        }
      }
    }
    return new Result(rekeyed, unchanged, failed);
  }
}

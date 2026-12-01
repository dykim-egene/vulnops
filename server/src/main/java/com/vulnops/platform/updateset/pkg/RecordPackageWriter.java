package com.vulnops.platform.updateset.pkg;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.updateset.pkg.BootstrapRecordWriter.Outcome;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 패키지 엔트리를 레코드 엔진으로 쓴다 (P-03 §9). {@link RecordContext#packageLoader}: system 권한, Update Set 캡처 없음,
 * 검증·런타임 DDL 수행.
 *
 * <p>멱등 규칙은 {@link BootstrapRecordWriter}와 같다 (P-01): 값이 같으면 sys_mod_count 그대로, 테넌트가 수정한 protected
 * 레코드는 건너뛴다.
 */
public final class RecordPackageWriter {

  private RecordPackageWriter() {}

  static Outcome write(
      RecordService records,
      RecordContext ctx,
      TableMeta table,
      PackageEntry entry,
      UUID scopeId,
      boolean baseline) {
    Map<String, Object> values = input(table, entry.payload());
    if (table.has("sys_scope") && !isScopeRecord(table)) {
      values.put("sys_scope", scopeId.toString());
    }
    if (table.has("sys_policy")) {
      values.put("sys_policy", baseline ? "protected" : "");
    }

    Optional<RecordData> current = records.get(ctx, table.name(), entry.sysId(), DisplayMode.FALSE);
    if (current.isEmpty()) {
      values.put("sys_id", entry.sysId().toString());
      records.insert(ctx, table.name(), values);
      return Outcome.INSERTED;
    }
    RecordData existing = current.get();
    if ("protected".equals(existing.get("sys_policy"))
        && !RecordContext.PACKAGE_USER.equals(existing.get("sys_updated_by"))) {
      return Outcome.SKIPPED_TENANT_MODIFIED;
    }
    dropBlankNoOps(values, existing);
    RecordData saved = records.update(ctx, table.name(), entry.sysId(), values, null, false);
    return saved.modCount() != existing.modCount() ? Outcome.UPDATED : Outcome.UNCHANGED;
  }

  /**
   * 엔트리 payload → 레코드 엔진 입력 (Package Loader·Update Set Commit 공용). 표준 컬럼·{@code sys_scope}·딕셔너리에 없는
   * 필드가 있으면 {@link PackageIntegrityException}.
   */
  public static Map<String, Object> input(TableMeta table, ObjectNode payload) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> field : payload.properties()) {
      String element = field.getKey();
      FieldMeta meta = table.field(element).orElse(null);
      if (meta == null || meta.isSystem() || "sys_scope".equals(element)) {
        throw new PackageIntegrityException(
            "column not allowed in payload: " + table.name() + "." + element);
      }
      values.put(element, value(field.getValue()));
    }
    return values;
  }

  /**
   * 스코프 레코드({@code sys_scope} 테이블)의 {@code sys_scope}는 패키지 스코프로 채우지 않는다 — 자기 자신을 참조하게 되어 insert 시
   * 참조 검증에 걸린다. 레코드 엔진 기본값(global)에 맡긴다.
   */
  public static boolean isScopeRecord(TableMeta table) {
    return "sys_scope".equals(table.name());
  }

  /**
   * 현재 값과 입력이 모두 빈 값(""·null)인 필드는 입력에서 뺀다. 입력 변환이 ""를 null로 바꾸므로 그대로 두면 불변 필드(예: 테이블 레코드의 element
   * "")가 바뀐 것으로 판정된다.
   */
  public static void dropBlankNoOps(Map<String, Object> values, RecordData current) {
    values.entrySet().removeIf(e -> blank(e.getValue()) && blank(current.get(e.getKey())));
  }

  private static boolean blank(Object v) {
    return v == null || "".equals(v);
  }

  /** JSON 값 → 레코드 엔진 입력. 객체·배열(json 타입 필드)은 JSON 문자열로 넘긴다. */
  public static Object value(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (node.isContainer()) {
      return node.toString();
    }
    if (node.isBoolean()) {
      return node.booleanValue();
    }
    if (node.isNumber()) {
      return node.numberValue();
    }
    return node.asString();
  }
}

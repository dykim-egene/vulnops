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

/**
 * 패키지 엔트리를 레코드 엔진으로 쓴다 (P-03 §9). {@link RecordContext#packageLoader}: system 권한, Update Set 캡처 없음,
 * 검증·런타임 DDL 수행.
 *
 * <p>멱등 규칙은 {@link BootstrapRecordWriter}와 같다 (P-01): 값이 같으면 sys_mod_count 그대로, 테넌트가 수정한 protected
 * 레코드는 건너뛴다.
 */
final class RecordPackageWriter {

  private RecordPackageWriter() {}

  static Outcome write(
      RecordService records,
      RecordContext ctx,
      TableMeta table,
      PackageEntry entry,
      UUID scopeId,
      boolean baseline) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> field : entry.payload().properties()) {
      String element = field.getKey();
      FieldMeta meta = table.field(element).orElse(null);
      if (meta == null || meta.isSystem() || "sys_scope".equals(element)) {
        throw new PackageIntegrityException(
            "column not allowed in payload: " + table.name() + "." + element);
      }
      values.put(element, value(field.getValue()));
    }
    if (table.has("sys_scope")) {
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
    RecordData saved = records.update(ctx, table.name(), entry.sysId(), values, null, false);
    return saved.modCount() != existing.modCount() ? Outcome.UPDATED : Outcome.UNCHANGED;
  }

  /** JSON 값 → 레코드 엔진 입력. 객체·배열(json 타입 필드)은 JSON 문자열로 넘긴다. */
  private static Object value(JsonNode node) {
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

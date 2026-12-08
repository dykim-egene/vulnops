package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Update Set 이관 공용 (P-07 §4): payload 변환, 권한 검사. */
public final class UpdateSetPayloads {

  /** 이관 payload에서 빼는 컬럼: 표준 컬럼 + 스코프(manifest.scope로 대상 환경에서 정한다) */
  static final String SCOPE = "sys_scope";

  static final JsonMapper JSON = JsonMapper.builder().build();

  private UpdateSetPayloads() {}

  /** 캡처 payload(레코드 전체) → 이관 payload. 원본은 바꾸지 않는다. */
  public static ObjectNode exportable(JsonNode captured) {
    ObjectNode out = JSON.createObjectNode();
    if (captured instanceof ObjectNode object) {
      for (Map.Entry<String, JsonNode> e : object.properties()) {
        if (!FieldMeta.SYSTEM_FIELDS.contains(e.getKey()) && !SCOPE.equals(e.getKey())) {
          out.set(e.getKey(), e.getValue());
        }
      }
    }
    return out;
  }

  /** 현재 레코드 → 이관 payload (앱 패키지 Export, 버전 비교) */
  public static ObjectNode exportable(TableMeta table, RecordData record) {
    return exportable(JSON.valueToTree(UpdateSetCaptureService.payload(table, record)));
  }

  /**
   * Back out 복원용 스냅샷: 이관 payload + {@code sys_scope}. {@code sys_policy}는 Commit이 바꾸지 않으므로 넣지 않는다.
   */
  static ObjectNode snapshot(TableMeta table, RecordData record) {
    ObjectNode out = exportable(table, record);
    if (table.has(SCOPE) && record.get(SCOPE) != null) {
      out.put(SCOPE, record.get(SCOPE).toString());
    }
    return out;
  }

  /** 이관·버전 API는 admin 전용 (P-07 §2) */
  static void requireAdmin(RecordContext ctx) {
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "ACCESS_DENIED", Msg.of("server.updateset.adminRole"));
    }
  }

  /**
   * @param what 대상 이름. 번역할 이름이면 {@link Msg}
   */
  static ApiException notFound(Object what) {
    return new ApiException(
        HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.updateset.whatNotFound", what));
  }

  static Map<String, Object> map(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }
}

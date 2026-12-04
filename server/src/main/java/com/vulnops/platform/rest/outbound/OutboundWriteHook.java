package com.vulnops.platform.rest.outbound;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자격증명·REST 메시지·원격 인스턴스 저장 규칙 (P-10 §6.3·6.4·6.7): alias 형식, type별 필수 값, URL 형식, 헤더·쿼리 JSON, 금지 헤더.
 * allowlist·IP는 환경마다 달라 저장 시가 아니라 호출 시 검사한다. 오류는 400 {@code errors[].field}.
 */
@Component
public class OutboundWriteHook implements SchemaWriteHook {

  static final Pattern ALIAS = Pattern.compile("^[a-z0-9_]+(\\.[a-z0-9_]+)*$");
  private static final Set<String> TABLES =
      Set.of("sys_credential", "sys_rest_message", "sys_rest_message_fn", "sys_remote_instance");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case "sys_credential" -> credential(r, errors);
      case "sys_rest_message" -> {
        url(r, "endpoint", errors);
        alias(r, "credential_alias", false, errors);
      }
      case "sys_rest_message_fn" -> function(r, errors);
      case "sys_remote_instance" -> {
        url(r, "url", errors);
        alias(r, "credential_alias", true, errors);
      }
      default -> {}
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  /** {@code api.example.com}, {@code *.example.com}, IP 리터럴 */
  private static final Pattern HOST_ENTRY =
      Pattern.compile("^(\\*\\.)?[A-Za-z0-9]([A-Za-z0-9.:-]*[A-Za-z0-9])?$");

  private static void credential(RecordData r, List<FieldError> errors) {
    alias(r, "alias", true, errors);
    String hosts = str(r.get("allowed_hosts")).trim();
    if (hosts.isEmpty()) {
      errors.add(
          new FieldError(
              "allowed_hosts", "이 자격증명을 보낼 호스트를 지정해야 합니다 (예: api.example.com, *.example.com)"));
    } else {
      for (String h : hosts.split(",")) {
        if (!HOST_ENTRY.matcher(h.trim()).matches()) {
          errors.add(new FieldError("allowed_hosts", "호스트 형식이 올바르지 않습니다: " + h.trim()));
          break;
        }
      }
    }
    String type = str(r.get("type"));
    switch (type) {
      case "basic" -> {
        if (str(r.get("user_name")).isBlank()) {
          errors.add(new FieldError("user_name", "Basic 자격증명에는 사용자 이름이 필요합니다"));
        }
      }
      case "api_key" -> {
        String name = str(r.get("header_name")).trim();
        if (name.isEmpty()) {
          errors.add(new FieldError("header_name", "API key 자격증명에는 헤더 이름이 필요합니다"));
        } else if (!"authorization".equals(name.toLowerCase(Locale.ROOT))) {
          try {
            OutboundHttpService.checkHeader(name, "");
          } catch (OutboundException ex) {
            errors.add(new FieldError("header_name", ex.getMessage()));
          }
        }
      }
      case "oauth_client_credentials" -> {
        if (str(r.get("client_id")).isBlank()) {
          errors.add(new FieldError("client_id", "OAuth 자격증명에는 Client ID가 필요합니다"));
        }
        url(r, "token_url", errors);
      }
      default -> {}
    }
  }

  private static void function(RecordData r, List<FieldError> errors) {
    headersOrQuery(r, "headers", true, errors);
    headersOrQuery(r, "query", false, errors);
    if (r.get("timeout_ms") instanceof Number n
        && (n.intValue() < 1 || n.intValue() > OutboundHttpService.MAX_TIMEOUT_MS)) {
      errors.add(
          new FieldError("timeout_ms", "1~" + OutboundHttpService.MAX_TIMEOUT_MS + " 사이여야 합니다"));
    }
  }

  private static void headersOrQuery(
      RecordData r, String field, boolean headers, List<FieldError> errors) {
    String raw = str(r.get(field));
    if (raw.isBlank()) {
      return;
    }
    JsonNode node;
    try {
      node = JSON.readTree(raw);
    } catch (RuntimeException ex) {
      errors.add(new FieldError(field, "JSON 객체여야 합니다 (예: {\"Accept\": \"application/json\"})"));
      return;
    }
    if (!node.isObject()) {
      errors.add(new FieldError(field, "JSON 객체여야 합니다"));
      return;
    }
    for (Map.Entry<String, JsonNode> p : node.properties()) {
      if (!p.getValue().isString()) {
        errors.add(new FieldError(field, "값은 문자열이어야 합니다: " + p.getKey()));
        return;
      }
      if (headers) {
        try {
          OutboundHttpService.checkHeader(p.getKey(), p.getValue().asString());
        } catch (OutboundException ex) {
          errors.add(new FieldError(field, ex.getMessage()));
          return;
        }
      }
    }
  }

  private static void url(RecordData r, String field, List<FieldError> errors) {
    String raw = str(r.get(field)).trim();
    if (raw.isEmpty()) {
      errors.add(new FieldError(field, "URL이 필요합니다"));
      return;
    }
    try {
      URI uri = URI.create(raw);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      if (!scheme.equals("https") && !scheme.equals("http")) {
        errors.add(new FieldError(field, "http(s) URL이어야 합니다"));
      } else if (uri.getHost() == null) {
        errors.add(new FieldError(field, "URL에 호스트가 없습니다"));
      } else if (uri.getRawUserInfo() != null) {
        errors.add(new FieldError(field, "URL에 사용자 정보를 넣을 수 없습니다 (자격증명 alias 사용)"));
      } else if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
        errors.add(new FieldError(field, "URL에 쿼리·fragment를 넣을 수 없습니다"));
      }
    } catch (IllegalArgumentException ex) {
      errors.add(new FieldError(field, "URL 형식이 올바르지 않습니다"));
    }
  }

  private static void alias(RecordData r, String field, boolean required, List<FieldError> errors) {
    String v = str(r.get(field)).trim();
    if (v.isEmpty()) {
      if (required) {
        errors.add(new FieldError(field, "필수 항목입니다"));
      }
      return;
    }
    if (!ALIAS.matcher(v).matches()) {
      errors.add(new FieldError(field, "소문자·숫자·_와 점(.)만 쓸 수 있습니다 (예: x_vuln.nvd)"));
    }
  }

  private static String str(Object v) {
    return v == null ? "" : v.toString();
  }
}

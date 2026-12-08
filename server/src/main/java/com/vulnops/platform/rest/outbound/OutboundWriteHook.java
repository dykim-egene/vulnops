package com.vulnops.platform.rest.outbound;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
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
          new FieldError("allowed_hosts", Msg.of("server.credential.allowedHosts.required")));
    } else {
      for (String h : hosts.split(",")) {
        if (!HOST_ENTRY.matcher(h.trim()).matches()) {
          errors.add(
              new FieldError(
                  "allowed_hosts", Msg.of("server.credential.allowedHosts.format", h.trim())));
          break;
        }
      }
    }
    String type = str(r.get("type"));
    switch (type) {
      case "basic" -> {
        if (str(r.get("user_name")).isBlank()) {
          errors.add(new FieldError("user_name", Msg.of("server.credential.basicUser")));
        }
      }
      case "api_key" -> {
        String name = str(r.get("header_name")).trim();
        if (name.isEmpty()) {
          errors.add(new FieldError("header_name", Msg.of("server.credential.apiKeyHeader")));
        } else if (!"authorization".equals(name.toLowerCase(Locale.ROOT))) {
          try {
            OutboundHttpService.checkHeader(name, "");
          } catch (OutboundException ex) {
            errors.add(new FieldError("header_name", ex.msg()));
          }
        }
      }
      case "oauth_client_credentials" -> {
        if (str(r.get("client_id")).isBlank()) {
          errors.add(new FieldError("client_id", Msg.of("server.credential.oauthClientId")));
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
          new FieldError(
              "timeout_ms", Msg.of("server.field.range", OutboundHttpService.MAX_TIMEOUT_MS)));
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
      errors.add(new FieldError(field, Msg.of("server.rest.jsonObjectExample")));
      return;
    }
    if (!node.isObject()) {
      errors.add(new FieldError(field, Msg.of("server.rest.jsonObject")));
      return;
    }
    for (Map.Entry<String, JsonNode> p : node.properties()) {
      if (!p.getValue().isString()) {
        errors.add(new FieldError(field, Msg.of("server.rest.stringValue", p.getKey())));
        return;
      }
      if (headers) {
        try {
          OutboundHttpService.checkHeader(p.getKey(), p.getValue().asString());
        } catch (OutboundException ex) {
          errors.add(new FieldError(field, ex.msg()));
          return;
        }
      }
    }
  }

  private static void url(RecordData r, String field, List<FieldError> errors) {
    String raw = str(r.get(field)).trim();
    if (raw.isEmpty()) {
      errors.add(new FieldError(field, Msg.of("server.url.required")));
      return;
    }
    try {
      URI uri = URI.create(raw);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      if (!scheme.equals("https") && !scheme.equals("http")) {
        errors.add(new FieldError(field, Msg.of("server.url.scheme")));
      } else if (uri.getHost() == null) {
        errors.add(new FieldError(field, Msg.of("server.url.noHost")));
      } else if (uri.getRawUserInfo() != null) {
        errors.add(new FieldError(field, Msg.of("server.url.userInfo")));
      } else if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
        errors.add(new FieldError(field, Msg.of("server.url.query")));
      }
    } catch (IllegalArgumentException ex) {
      errors.add(new FieldError(field, Msg.of("server.url.format")));
    }
  }

  private static void alias(RecordData r, String field, boolean required, List<FieldError> errors) {
    String v = str(r.get(field)).trim();
    if (v.isEmpty()) {
      if (required) {
        errors.add(new FieldError(field, Msg.of("server.field.required")));
      }
      return;
    }
    if (!ALIAS.matcher(v).matches()) {
      errors.add(new FieldError(field, Msg.of("server.credential.alias")));
    }
  }

  private static String str(Object v) {
    return v == null ? "" : v.toString();
  }
}

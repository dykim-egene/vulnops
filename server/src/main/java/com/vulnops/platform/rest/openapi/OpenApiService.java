package com.vulnops.platform.rest.openapi;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.scripted.RestRoutes;
import com.vulnops.platform.rest.scripted.ScriptedRestCache;
import com.vulnops.platform.rest.scripted.ScriptedRestController;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.ui.ChoiceLoader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 딕셔너리·Scripted REST 정의에서 OpenAPI 3.1 문서를 만든다 (P-10 §4.2). 라이브러리 없이 Map으로 조립한다. 스키마에는 호출자가 조건 없이 읽을
 * 수 있는 필드만 넣고, 테이블을 읽을 수 없으면 404다.
 */
@Service
public class OpenApiService {

  static final String OPENAPI_VERSION = "3.1.0";
  private static final String PROBLEM = "#/components/schemas/Problem";

  private final RecordService records;
  private final ChoiceLoader choices;
  private final ScriptedRestCache scripted;
  private final AclEngine acl;

  public OpenApiService(
      RecordService records, ChoiceLoader choices, ScriptedRestCache scripted, AclEngine acl) {
    this.records = records;
    this.choices = choices;
    this.scripted = scripted;
    this.acl = acl;
  }

  // ---------------------------------------------------------------- Table API

  public Map<String, Object> table(RecordContext ctx, String tableName) {
    TableMeta table = records.table(ctx, tableName);
    List<FieldMeta> fields = records.describe(ctx, table).orElseThrow(RecordErrors::tableNotFound);
    String name = table.name();
    String schema = "#/components/schemas/" + name;

    Map<String, Object> props = new LinkedHashMap<>();
    List<String> required = new ArrayList<>();
    for (FieldMeta f : fields) {
      props.put(f.element(), fieldSchema(ctx, f));
      if (f.mandatory() && !f.isSystem() && blank(f.defaultValue())) {
        required.add(f.element());
      }
    }
    Map<String, Object> record = obj("type", "object", "properties", props);
    Map<String, Object> input = obj("type", "object", "properties", writable(props));
    if (!required.isEmpty()) {
      input.put("required", required);
    }

    Map<String, Object> schemas = new LinkedHashMap<>();
    schemas.put(name, record);
    schemas.put(name + "_input", input);
    schemas.put("Problem", problemSchema());

    Map<String, Object> sysIdParam =
        obj("name", "sys_id", "in", "path", "required", true, "schema", uuid());
    Map<String, Object> single = resultOf(ref(schema));
    Map<String, Object> list = resultOf(obj("type", "array", "items", ref(schema)));
    Map<String, Object> body = jsonBody(ref(schema + "_input"));
    String tag = table.label() == null ? name : table.label();

    Map<String, Object> collection = new LinkedHashMap<>();
    collection.put(
        "get",
        op(
            tag,
            "List " + name,
            listParams(),
            null,
            responses(
                "200",
                obj(
                    "description",
                    "OK",
                    "headers",
                    obj(
                        "X-Total-Count",
                        obj("schema", obj("type", "integer")),
                        "Link",
                        obj("schema", str())),
                    "content",
                    json(list)))));
    collection.put(
        "post", op(tag, "Create " + name, List.of(), body, responses("201", ok(single))));

    Map<String, Object> item = new LinkedHashMap<>();
    item.put(
        "get", op(tag, "Get " + name, List.of(sysIdParam), null, responses("200", ok(single))));
    Map<String, Object> ifMatch =
        obj(
            "name",
            "If-Match",
            "in",
            "header",
            "required",
            false,
            "schema",
            str(),
            "description",
            "sys_mod_count (optimistic locking)");
    item.put(
        "patch",
        op(
            tag,
            "Update " + name,
            List.of(sysIdParam, ifMatch),
            body,
            responses("200", ok(single))));
    item.put(
        "put",
        op(
            tag,
            "Replace " + name,
            List.of(sysIdParam, ifMatch),
            body,
            responses("200", ok(single))));
    item.put(
        "delete",
        op(
            tag,
            "Delete " + name,
            List.of(sysIdParam),
            null,
            responses("204", obj("description", "Deleted"))));

    Map<String, Object> paths = new LinkedHashMap<>();
    paths.put("/api/v1/table/" + name, collection);
    paths.put("/api/v1/table/" + name + "/{sys_id}", item);
    return document(tag + " — Table API", paths, schemas);
  }

  private Map<String, Object> fieldSchema(RecordContext ctx, FieldMeta f) {
    Map<String, Object> s =
        switch (f.type()) {
          case INTEGER -> obj("type", "integer", "format", "int32");
          case LONG -> obj("type", "integer", "format", "int64");
          case DECIMAL -> obj("type", "number");
          case BOOLEAN -> obj("type", "boolean");
          case DATE_TIME -> obj("type", "string", "format", "date-time");
          case DATE -> obj("type", "string", "format", "date");
          case UUID -> uuid();
          case JSON -> new LinkedHashMap<>();
          default ->
              f.maxLength() == null ? str() : obj("type", "string", "maxLength", f.maxLength());
        };
    if (f.label() != null) {
      s.put("title", f.label());
    }
    if (f.isReference()) {
      s.put("x-reference", f.reference());
    }
    if (f.isChoice()) {
      List<String> values =
          choices.choices(ctx.tenant(), f).stream()
              .filter(c -> !c.inactive())
              .map(ChoiceLoader.Choice::value)
              .toList();
      if (!values.isEmpty()) {
        s.put("enum", values);
      }
    }
    if (f.readOnly() || f.isSystem()) {
      s.put("readOnly", true);
    }
    return s;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> writable(Map<String, Object> props) {
    Map<String, Object> out = new LinkedHashMap<>();
    props.forEach((k, v) -> {
      if (!Boolean.TRUE.equals(((Map<String, Object>) v).get("readOnly"))) {
        out.put(k, v);
      }
    });
    return out;
  }

  private static List<Object> listParams() {
    return List.of(
        query("query", str(), "Encoded query (e.g. state=1^ORDERBYDESCsys_created_on)"),
        query("fields", str(), "Comma-separated fields to return"),
        query(
            "limit",
            obj(
                "type",
                "integer",
                "default",
                RecordService.DEFAULT_LIMIT,
                "maximum",
                RecordService.MAX_LIMIT),
            null),
        query("offset", obj("type", "integer", "default", 0), null),
        query(
            "display_value", obj("type", "string", "enum", List.of("false", "true", "all")), null),
        query("exclude_reference_link", obj("type", "boolean"), null),
        query("view", str(), "Form/list view name"));
  }

  // ---------------------------------------------------------------- Scripted REST

  public Map<String, Object> scripted(RecordContext ctx, String scope, String apiId) {
    RestRoutes.Api api =
        scripted.api(ctx.tenant(), scope, apiId).orElseThrow(RecordErrors::recordNotFound);
    if (!ctx.system() && !acl.checkRestEndpoint(ctx, scope + "." + apiId)) {
      throw RecordErrors.recordNotFound();
    }
    Map<String, Object> paths = new LinkedHashMap<>();
    for (RestRoutes.Operation o : api.operations()) {
      if (!ScriptedRestController.allowedByRoles(ctx, o.roles())) {
        continue; // 실행할 수 없는 operation은 문서에 넣지 않는다
      }
      List<Object> params = new ArrayList<>();
      StringBuilder rel = new StringBuilder();
      for (String seg : o.segments()) {
        rel.append('/').append(seg);
        if (seg.startsWith("{") && seg.endsWith("}")) {
          params.add(
              obj(
                  "name",
                  seg.substring(1, seg.length() - 1),
                  "in",
                  "path",
                  "required",
                  true,
                  "schema",
                  str()));
        }
      }
      String base = "/api/v1/x/" + scope + "/" + apiId;
      Map<String, Object> operation =
          op(
              api.name(),
              o.name(),
              params,
              "GET".equals(o.method()) || "DELETE".equals(o.method())
                  ? null
                  : jsonBody(new LinkedHashMap<>()),
              responses("200", obj("description", "OK", "content", json(new LinkedHashMap<>()))));
      if (!o.roles().isEmpty()) {
        operation.put(
            "description", "Roles: " + String.join(", ", o.roles().stream().sorted().toList()));
      }
      addPath(paths, base + "/" + o.version() + rel, o.method(), operation);
      if (o.version().equals(api.defaultVersion())) {
        addPath(paths, base + rel, o.method(), operation);
      }
    }
    return document(api.name() + " — Scripted REST", paths, obj("Problem", problemSchema()));
  }

  @SuppressWarnings("unchecked")
  private static void addPath(
      Map<String, Object> paths, String path, String method, Map<String, Object> operation) {
    ((Map<String, Object>) paths.computeIfAbsent(path, k -> new LinkedHashMap<>()))
        .put(method.toLowerCase(java.util.Locale.ROOT), operation);
  }

  // ---------------------------------------------------------------- 공통 조립

  private static Map<String, Object> document(
      String title, Map<String, Object> paths, Map<String, Object> schemas) {
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("openapi", OPENAPI_VERSION);
    doc.put("info", obj("title", title, "version", "v1"));
    doc.put("paths", paths);
    doc.put(
        "components",
        obj(
            "schemas",
            schemas,
            "securitySchemes",
            obj(
                "bearer",
                obj("type", "http", "scheme", "bearer", "bearerFormat", "JWT"),
                "oauth2",
                obj(
                    "type",
                    "oauth2",
                    "flows",
                    obj(
                        "clientCredentials",
                        obj("tokenUrl", "/oauth/token", "scopes", Map.of()))))));
    doc.put("security", List.of(obj("bearer", List.of()), obj("oauth2", List.of())));
    return doc;
  }

  private static Map<String, Object> op(
      String tag,
      String summary,
      List<?> params,
      Map<String, Object> body,
      Map<String, Object> responses) {
    Map<String, Object> o = obj("tags", List.of(tag), "summary", summary);
    if (!params.isEmpty()) {
      o.put("parameters", params);
    }
    if (body != null) {
      o.put("requestBody", body);
    }
    o.put("responses", responses);
    return o;
  }

  private static Map<String, Object> responses(String code, Map<String, Object> success) {
    Map<String, Object> r = new LinkedHashMap<>();
    r.put(code, success);
    for (String[] e :
        new String[][] {
          {"400", "Validation error"},
          {"401", "Unauthenticated"},
          {"403", "Access denied"},
          {"404", "Not found"},
          {"409", "Conflict"}
        }) {
      r.put(
          e[0],
          obj(
              "description",
              e[1],
              "content",
              obj("application/problem+json", obj("schema", ref(PROBLEM)))));
    }
    return r;
  }

  private static Map<String, Object> problemSchema() {
    return obj(
        "type",
        "object",
        "properties",
        obj(
            "type",
            str(),
            "title",
            str(),
            "status",
            obj("type", "integer"),
            "detail",
            str(),
            "code",
            str()));
  }

  private static Map<String, Object> resultOf(Map<String, Object> schema) {
    return obj("type", "object", "properties", obj("result", schema));
  }

  private static Map<String, Object> ok(Map<String, Object> schema) {
    return obj("description", "OK", "content", json(schema));
  }

  private static Map<String, Object> json(Map<String, Object> schema) {
    return obj("application/json", obj("schema", schema));
  }

  private static Map<String, Object> jsonBody(Map<String, Object> schema) {
    return obj("required", true, "content", json(schema));
  }

  private static Map<String, Object> query(String name, Map<String, Object> schema, String desc) {
    Map<String, Object> p = obj("name", name, "in", "query", "required", false, "schema", schema);
    if (desc != null) {
      p.put("description", desc);
    }
    return p;
  }

  private static Map<String, Object> ref(String target) {
    return obj("$ref", target);
  }

  private static Map<String, Object> str() {
    return obj("type", "string");
  }

  private static Map<String, Object> uuid() {
    return obj("type", "string", "format", "uuid");
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** 순서를 지키는 변경 가능한 Map (키·값 쌍) */
  static Map<String, Object> obj(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }
}

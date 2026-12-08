package com.vulnops.platform.rest.scripted;

import com.vulnops.common.ApiException;
import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.platform.script.api.RestResponseHandle;
import com.vulnops.platform.security.acl.AclEngine;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Scripted REST 디스패처 (P-10 §3.2·§3.3): {@code /api/v1/x/{scope}/{api_id}[/v{n}]/{path}}. 인증은
 * SecurityConfig 기본 규칙(인증 필요)을 따른다. 권한: operation roles → rest_endpoint execute ACL.
 */
@RestController
public class ScriptedRestController {

  static final String PREFIX = "/api/v1/x/";
  static final int MAX_BODY_BYTES = 1024 * 1024;

  /** 스크립트에 넘기지 않는 요청 헤더 (자격증명) */
  static final Set<String> HIDDEN_HEADERS =
      Set.of("authorization", "cookie", "proxy-authorization");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ScriptedRestCache cache;
  private final AclEngine acl;
  private final ScriptRunner runner;
  private final MessageResolver messages;

  public ScriptedRestController(
      ScriptedRestCache cache, AclEngine acl, ScriptRunner runner, MessageResolver messages) {
    this.cache = cache;
    this.acl = acl;
    this.runner = runner;
    this.messages = messages;
  }

  @RequestMapping({"/api/v1/x/{scope}/{apiId}", "/api/v1/x/{scope}/{apiId}/**"})
  ResponseEntity<?> dispatch(HttpServletRequest request) throws IOException {
    RecordContext ctx = RecordContext.currentUser();
    List<String> segments = segments(request);
    if (segments.size() < 2) {
      throw notFound();
    }
    String scope = segments.get(0);
    String apiId = segments.get(1);
    RestRoutes.Api api =
        cache.api(ctx.tenant(), scope, apiId).orElseThrow(ScriptedRestController::notFound);

    List<String> path = new ArrayList<>(segments.subList(2, segments.size()));
    String version = api.defaultVersion();
    if (!path.isEmpty() && RestRoutes.VERSION.matcher(path.getFirst()).matches()) {
      version = path.removeFirst();
    }
    String method = request.getMethod().toUpperCase(Locale.ROOT);
    RestRoutes.Match match = RestRoutes.match(api.operations(), version, method, path);
    if (match instanceof RestRoutes.MethodNotAllowed m) {
      return methodNotAllowed(m.allowed());
    }
    if (!(match instanceof RestRoutes.Found found)) {
      throw notFound();
    }
    RestRoutes.Operation op = found.operation();

    if (!allowedByRoles(ctx, op.roles()) || !acl.checkRestEndpoint(ctx, scope + "." + apiId)) {
      throw RecordErrors.forbidden();
    }

    ObjectNode req = JSON.createObjectNode();
    req.put("method", method);
    req.put("path", "/" + String.join("/", path));
    ObjectNode params = req.putObject("pathParams");
    found.pathParams().forEach(params::put);
    ObjectNode query = req.putObject("queryParams");
    request
        .getParameterMap()
        .forEach((name, values) -> {
          var arr = query.putArray(name);
          for (String v : values) {
            arr.add(v);
          }
        });
    ObjectNode headers = req.putObject("headers");
    for (String name : Collections.list(request.getHeaderNames())) {
      String lower = name.toLowerCase(Locale.ROOT);
      if (!HIDDEN_HEADERS.contains(lower)) {
        headers.put(lower, String.join(", ", Collections.list(request.getHeaders(name))));
      }
    }
    req.set("body", body(request));
    ObjectNode user = req.putObject("user");
    user.put("sysId", ctx.userSysId() == null ? null : ctx.userSysId().toString());
    user.put("userName", ctx.actor());

    RestResponseHandle response = new RestResponseHandle();
    runner.runRest(
        ctx,
        api.scope(),
        api.apiId(),
        op.sysId(),
        op.modCount(),
        op.script(),
        JSON.writeValueAsString(req),
        response);
    return toResponse(response);
  }

  public static boolean allowedByRoles(RecordContext ctx, Set<String> roles) {
    return roles.isEmpty()
        || ctx.system()
        || ctx.hasRole("admin")
        || roles.stream().anyMatch(ctx::hasRole);
  }

  private static ResponseEntity<?> toResponse(RestResponseHandle r) {
    if (r.errorStatus() != null) {
      HttpStatus status = HttpStatus.resolve(r.errorStatus());
      throw new ApiException(
          status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status,
          "SCRIPTED_REST_ERROR",
          Msg.text(r.errorDetail()));
    }
    HttpHeaders headers = new HttpHeaders();
    r.headers().forEach(headers::set);
    int status = r.status() == null ? (r.bodySet() ? 200 : 204) : r.status();
    if (!r.bodySet() || status == 204 || status == 304) {
      return ResponseEntity.status(status).headers(headers).build();
    }
    headers.setContentType(MediaType.APPLICATION_JSON);
    return ResponseEntity.status(status).headers(headers).body("{\"result\":" + r.bodyJson() + "}");
  }

  /** {@code /api/v1/x/} 이후 경로 세그먼트 (URL 디코딩, 빈 세그먼트 제외) */
  static List<String> segments(HttpServletRequest request) {
    String uri = request.getRequestURI().substring(request.getContextPath().length());
    if (!uri.startsWith(PREFIX)) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (String s : uri.substring(PREFIX.length()).split("/")) {
      if (!s.isEmpty()) {
        out.add(UriUtils.decode(s, StandardCharsets.UTF_8));
      }
    }
    return out;
  }

  private static JsonNode body(HttpServletRequest request) throws IOException {
    if (request.getContentLengthLong() > MAX_BODY_BYTES) {
      throw tooLarge();
    }
    byte[] bytes;
    try (InputStream in = request.getInputStream()) {
      bytes = in.readNBytes(MAX_BODY_BYTES + 1);
    }
    if (bytes.length > MAX_BODY_BYTES) {
      throw tooLarge();
    }
    String text = new String(bytes, StandardCharsets.UTF_8);
    if (text.isBlank()) {
      return JSON.nullNode();
    }
    try {
      return JSON.readTree(text);
    } catch (JacksonException e) {
      throw RecordErrors.badRequest("INVALID_JSON", Msg.of("server.rest.bodyNotJson"));
    }
  }

  private ResponseEntity<ProblemDetail> methodNotAllowed(Set<String> allowed) {
    ProblemDetail body =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.METHOD_NOT_ALLOWED,
            messages.resolve(Msg.of("server.rest.methodNotAllowed")));
    body.setProperty("code", "METHOD_NOT_ALLOWED");
    return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
        .header(HttpHeaders.ALLOW, String.join(", ", allowed))
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(body);
  }

  private static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.rest.apiNotFound"));
  }

  private static ApiException tooLarge() {
    return new ApiException(
        HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE", Msg.of("server.rest.bodyTooLarge"));
  }
}

package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.outbound.CredentialResolver;
import com.vulnops.platform.rest.outbound.OutboundException;
import com.vulnops.platform.rest.outbound.OutboundHttpService;
import com.vulnops.platform.rest.outbound.RestMessageService;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.platform.security.oauth.ApiLogWriter;
import com.vulnops.tenant.TenantKey;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 원격 Update Set 가져오기 — 대상 측 (P-10 §6.7, P-07 §4). 원본의 {@code /api/v1/updateset/source/**}를 OAuth
 * client credentials 자격증명으로 호출하고, 받은 Export JSON은 파일 Import와 같은 {@link
 * RemoteUpdateSetService#importPackage}로 Loaded가 된다 (checksum 검증은 Preview에서). 호출은 Outbound와 같은 SSRF
 * 검사·allowlist를 거친다. 권한: admin.
 */
@Service
public class RemoteInstanceService {

  static final String TABLE = "sys_remote_instance";
  static final String SOURCE_PATH = "/api/v1/updateset/source/sets";
  static final int MAX_PACKAGE_BYTES = 10 * 1024 * 1024;
  static final int TIMEOUT_MS = 30_000;

  private final RecordService records;
  private final OutboundHttpService http;
  private final CredentialResolver credentials;
  private final SystemPropertyService properties;
  private final RemoteUpdateSetService remotes;
  private final ApiLogWriter apiLog;

  public RemoteInstanceService(
      RecordService records,
      OutboundHttpService http,
      CredentialResolver credentials,
      SystemPropertyService properties,
      RemoteUpdateSetService remotes,
      ApiLogWriter apiLog) {
    this.records = records;
    this.http = http;
    this.credentials = credentials;
    this.properties = properties;
    this.remotes = remotes;
    this.apiLog = apiLog;
  }

  private record Instance(UUID sysId, String name, String base, String alias) {}

  public Map<String, Object> test(RecordContext ctx, UUID id) {
    List<Map<String, Object>> sets = sets(ctx, id);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("ok", true);
    out.put("sets", sets.size());
    return out;
  }

  public List<Map<String, Object>> sets(RecordContext ctx, UUID id) {
    Instance inst = instance(ctx, id);
    JsonNode body = json(get(ctx, inst, SOURCE_PATH, OutboundHttpService.MAX_RESPONSE_BYTES));
    JsonNode result = body.path("result");
    if (!result.isArray()) {
      throw remote(Msg.of("server.remote.format"));
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (JsonNode n : result) {
      Map<String, Object> m = new LinkedHashMap<>();
      for (String f : List.of("sys_id", "name", "scope", "description", "completed_on")) {
        m.put(f, n.path(f).isNull() || n.path(f).isMissingNode() ? null : n.path(f).asString());
      }
      m.put("entries", n.path("entries").asLong(0));
      out.add(m);
    }
    return out;
  }

  public Map<String, Object> retrieve(RecordContext ctx, UUID id, UUID setId) {
    Instance inst = instance(ctx, id);
    String body = get(ctx, inst, SOURCE_PATH + "/" + setId + "/export", MAX_PACKAGE_BYTES);
    Map<String, Object> loaded =
        remotes.importPackage(ctx, body.getBytes(StandardCharsets.UTF_8), inst.name());
    // last_retrieved_on은 읽기 전용 — 권한은 위에서 레코드 read·admin으로 확인했다
    records.update(
        RecordContext.system(ctx.tenant(), ctx.actor()),
        TABLE,
        inst.sysId(),
        Map.of("last_retrieved_on", OffsetDateTime.now(ZoneOffset.UTC)),
        null,
        false);
    return loaded;
  }

  private Instance instance(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    RecordData r =
        records.get(ctx, TABLE, id, DisplayMode.FALSE).orElseThrow(RecordErrors::recordNotFound);
    if (!Boolean.TRUE.equals(r.get("active"))) {
      throw new ApiException(
          HttpStatus.CONFLICT, "REMOTE_INACTIVE", Msg.of("server.remote.inactive"));
    }
    String alias = (String) r.get("credential_alias");
    if (alias == null || alias.isBlank()) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_REQUEST", Msg.of("server.remote.alias"));
    }
    String base = ((String) r.get("url")).trim();
    while (base.endsWith("/")) {
      base = base.substring(0, base.length() - 1);
    }
    return new Instance(r.sysId(), (String) r.get("name"), base, alias.trim());
  }

  private String get(RecordContext ctx, Instance inst, String path, int maxBytes) {
    TenantKey tenant = ctx.tenant();
    long start = System.nanoTime();
    int status = 0;
    URI uri = null;
    try {
      String allowlist =
          properties
              .get(tenant, RestMessageService.PROP_ALLOWLIST)
              .map(SystemPropertyService.Property::value)
              .orElse("");
      uri = http.check(inst.base() + path, allowlist);
      if (!"oauth_client_credentials".equals(credentials.type(tenant, inst.alias()))) {
        throw new OutboundException("CREDENTIAL", Msg.of("server.remote.credentialType"));
      }
      long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
      var auth = credentials.header(tenant, inst.alias(), uri.getHost(), allowlist, deadline);
      OutboundHttpService.Response res =
          http.execute(
              new OutboundHttpService.Request(
                  "GET",
                  uri,
                  Map.of("Accept", "application/json"),
                  null,
                  auth.orElse(null),
                  CredentialResolver.remainingMs(deadline),
                  allowlist,
                  maxBytes));
      status = res.status();
      if (res.status() == 401 || res.status() == 403) {
        throw remote(Msg.of("server.remote.auth", res.status()));
      }
      if (res.status() == 404) {
        throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.remote.notFound"));
      }
      if (res.status() == 409) {
        throw new ApiException(
            HttpStatus.CONFLICT, "UPDATE_SET_NOT_COMPLETE", Msg.of("server.remote.notComplete"));
      }
      if (res.status() != 200) {
        throw remote(Msg.of("server.remote.failed", res.status()));
      }
      return res.body();
    } catch (OutboundException e) {
      HttpStatus s =
          switch (e.code()) {
            case "INVALID_REQUEST", "BLOCKED_HOST", "BLOCKED_ADDRESS", "CREDENTIAL" ->
                HttpStatus.BAD_REQUEST;
            default -> HttpStatus.BAD_GATEWAY;
          };
      throw new ApiException(s, "REMOTE_" + e.code(), e.msg());
    } finally {
      apiLog.submit(
          new ApiLogWriter.Entry(
              tenant,
              null,
              null,
              ctx.userSysId(),
              "outbound",
              "GET",
              uri == null ? inst.base() : uri.getHost() + uri.getRawPath(),
              status,
              (System.nanoTime() - start) / 1_000_000,
              null,
              UUID.randomUUID().toString()));
    }
  }

  private static JsonNode json(String body) {
    try {
      return UpdateSetPayloads.JSON.readTree(body);
    } catch (RuntimeException e) {
      throw remote(Msg.of("server.remote.notJson"));
    }
  }

  private static ApiException remote(Msg message) {
    return new ApiException(HttpStatus.BAD_GATEWAY, "REMOTE_ERROR", message);
  }
}

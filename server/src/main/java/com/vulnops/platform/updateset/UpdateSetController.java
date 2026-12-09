package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.updateset.CurrentUpdateSetResolver.UpdateSetRef;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

/**
 * Update Set API (P-07 §6). 현재 세트 조회·전환(M2) + 완료·Export·Import·Preview·Commit·Back out·버전(M4).
 * 세트·엔트리 목록은 Table API.
 */
@RestController
@RequestMapping("/api/v1/updateset")
public class UpdateSetController {

  /** Import 본문 최대 크기 (security.md: 업로드 크기 제한) */
  static final int MAX_IMPORT_BYTES = 10 * 1024 * 1024;

  private final UpdateSetService updateSets;
  private final UpdateSetExportService exports;
  private final RemoteUpdateSetService remotes;
  private final UpdateSetVersionService versions;
  private final RemoteInstanceService instances;

  public UpdateSetController(
      UpdateSetService updateSets,
      UpdateSetExportService exports,
      RemoteUpdateSetService remotes,
      UpdateSetVersionService versions,
      RemoteInstanceService instances) {
    this.updateSets = updateSets;
    this.exports = exports;
    this.remotes = remotes;
    this.versions = versions;
    this.instances = instances;
  }

  record ResolveRequest(String resolution) {}

  record RestoreRequest(String versionId) {}

  @PostMapping("/{id}/complete")
  Map<String, Object> complete(@PathVariable String id) {
    RecordContext ctx = RecordContext.currentUser();
    return result(exports.complete(ctx, uuid("id", id)), ctx);
  }

  @GetMapping("/{id}/export")
  ResponseEntity<String> export(@PathVariable String id) {
    ObjectNode doc = exports.export(RecordContext.currentUser(), uuid("id", id));
    String file = "updateset-" + doc.path("manifest").path("name").asString("export") + ".json";
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(file, StandardCharsets.UTF_8)
                .build()
                .toString())
        .body(UpdateSetPayloads.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc));
  }

  @PostMapping(value = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Map<String, Object>> importPackage(HttpServletRequest request) throws IOException {
    RecordContext ctx = RecordContext.currentUser();
    if (request.getContentLengthLong() > MAX_IMPORT_BYTES) {
      throw tooLarge();
    }
    byte[] body;
    try (InputStream in = request.getInputStream()) {
      body = in.readNBytes(MAX_IMPORT_BYTES + 1);
    }
    if (body.length > MAX_IMPORT_BYTES) {
      throw tooLarge();
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(Map.of("result", remotes.importPackage(ctx, body)));
  }

  @PostMapping("/remote/{id}/preview")
  Map<String, Object> preview(@PathVariable String id) {
    return Map.of("result", remotes.preview(RecordContext.currentUser(), uuid("id", id)));
  }

  @PatchMapping("/remote/{id}/problems/{pid}")
  Map<String, Object> resolve(
      @PathVariable String id, @PathVariable String pid, @RequestBody ResolveRequest body) {
    return Map.of(
        "result",
        remotes.resolve(
            RecordContext.currentUser(),
            uuid("id", id),
            uuid("pid", pid),
            body == null ? null : body.resolution()));
  }

  @PostMapping("/remote/{id}/commit")
  Map<String, Object> commit(@PathVariable String id) {
    return Map.of("result", remotes.commit(RecordContext.currentUser(), uuid("id", id)));
  }

  @PostMapping("/remote/{id}/backout")
  Map<String, Object> backout(@PathVariable String id) {
    return Map.of("result", remotes.backout(RecordContext.currentUser(), uuid("id", id)));
  }

  // ------------------------------------------------ 원격 가져오기 (P-10 §6.7)

  /** 원본 측: 연계 토큰 허용 경로. admin 또는 update_set_source */
  @GetMapping("/source/sets")
  Map<String, Object> sourceSets() {
    return Map.of("result", exports.completeSets(RecordContext.currentUser()));
  }

  @GetMapping("/source/sets/{id}/export")
  ResponseEntity<String> sourceExport(@PathVariable String id) {
    ObjectNode doc = exports.exportForSource(RecordContext.currentUser(), uuid("id", id));
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .body(UpdateSetPayloads.JSON.writeValueAsString(doc));
  }

  @PostMapping("/remote-instances/{id}/test")
  Map<String, Object> remoteTest(@PathVariable String id) {
    return Map.of("result", instances.test(RecordContext.currentUser(), uuid("id", id)));
  }

  @GetMapping("/remote-instances/{id}/sets")
  Map<String, Object> remoteSets(@PathVariable String id) {
    return Map.of("result", instances.sets(RecordContext.currentUser(), uuid("id", id)));
  }

  record RetrieveRequest(String setId) {}

  @PostMapping("/remote-instances/{id}/retrieve")
  ResponseEntity<Map<String, Object>> remoteRetrieve(
      @PathVariable String id, @RequestBody RetrieveRequest body) {
    UUID setId = uuid("setId", body == null ? null : body.setId());
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            Map.of(
                "result", instances.retrieve(RecordContext.currentUser(), uuid("id", id), setId)));
  }

  @GetMapping("/versions/{table}/{sysId}")
  Map<String, Object> versionList(@PathVariable String table, @PathVariable String sysId) {
    return Map.of(
        "result", versions.list(RecordContext.currentUser(), table, uuid("sysId", sysId)));
  }

  @GetMapping("/versions/{table}/{sysId}/diff")
  Map<String, Object> versionDiff(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestParam String from,
      @RequestParam(required = false) String to) {
    return Map.of(
        "result",
        versions.diff(
            RecordContext.currentUser(),
            table,
            uuid("sysId", sysId),
            uuid("from", from),
            to == null || to.isBlank() ? null : uuid("to", to)));
  }

  @PostMapping("/versions/{table}/{sysId}/restore")
  Map<String, Object> versionRestore(
      @PathVariable String table, @PathVariable String sysId, @RequestBody RestoreRequest body) {
    RecordData saved =
        versions.restore(
            RecordContext.currentUser(),
            table,
            uuid("sysId", sysId),
            uuid("versionId", body == null ? null : body.versionId()));
    return Map.of(
        "result", Map.of("sysId", saved.sysId().toString(), "modCount", saved.modCount()));
  }

  private static ApiException tooLarge() {
    return new ApiException(
        HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE", Msg.of("server.package.tooLarge"));
  }

  static UUID uuid(String field, String value) {
    try {
      return UUID.fromString(value == null ? "" : value);
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_FAILED",
          Msg.of("server.request.invalidParam", field),
          List.of(new ApiException.FieldError(field, Msg.of("server.request.uuid"))));
    }
  }

  record SetCurrentRequest(String sysId) {}

  @GetMapping("/current")
  Map<String, Object> current() {
    RecordContext ctx = RecordContext.currentUser();
    return result(updateSets.current(ctx).orElse(null), ctx);
  }

  record SetScopeRequest(String sysId) {}

  /** 선택기: 고를 수 있는 스코프 (fulfiller) */
  @GetMapping("/scopes")
  Map<String, Object> scopes() {
    return Map.of("result", updateSets.scopes(RecordContext.currentUser()));
  }

  /** 선택기: 현재 스코프의 진행 중인 세트 (fulfiller) */
  @GetMapping("/in-progress")
  Map<String, Object> inProgress() {
    return Map.of("result", updateSets.inProgressSets(RecordContext.currentUser()));
  }

  /** 현재 스코프(Application). 기본은 global */
  @GetMapping("/scope")
  Map<String, Object> currentScope() {
    return Map.of("result", updateSets.currentScope(RecordContext.currentUser()));
  }

  @PutMapping("/scope")
  Map<String, Object> setCurrentScope(@RequestBody SetScopeRequest body) {
    RecordContext ctx = RecordContext.currentUser();
    UUID sysId;
    try {
      sysId = UUID.fromString(body == null || body.sysId() == null ? "" : body.sysId());
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_FAILED",
          Msg.of("server.request.invalidParam", "sysId"),
          List.of(new ApiException.FieldError("sysId", Msg.of("server.request.uuid"))));
    }
    return Map.of("result", updateSets.setCurrentScope(ctx, sysId));
  }

  @PutMapping("/current")
  Map<String, Object> setCurrent(@RequestBody SetCurrentRequest body) {
    RecordContext ctx = RecordContext.currentUser();
    UUID sysId;
    try {
      sysId = UUID.fromString(body == null || body.sysId() == null ? "" : body.sysId());
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_FAILED",
          Msg.of("server.request.invalidParam", "sysId"),
          List.of(new ApiException.FieldError("sysId", Msg.of("server.request.uuid"))));
    }
    return result(updateSets.setCurrent(ctx, sysId), ctx);
  }

  /** {@code scope}: 세트의 스코프 이름 (같은 이름의 Default가 스코프마다 있어 구분용) */
  private Map<String, Object> result(UpdateSetRef set, RecordContext ctx) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("sysId", set == null ? null : set.sysId().toString());
    out.put("name", set == null ? null : set.name());
    out.put("state", set == null ? null : set.state());
    out.put("application", set == null ? null : set.application().toString());
    out.put("scope", set == null ? null : updateSets.scopeName(ctx, set.application()));
    return Map.of("result", out);
  }
}

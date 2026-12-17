package com.vulnops.platform.updateset;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptKind;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.platform.script.ScriptSyntaxValidator;
import com.vulnops.platform.updateset.pkg.PackageChecksum;
import com.vulnops.platform.updateset.pkg.PackageEntry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Preview 검사 (P-07 §4). 대상 환경(현재 테넌트)의 상태와 Remote Update Set을 비교해 문제 목록을 만든다. 읽기만 한다.
 *
 * <ul>
 *   <li>error(해결 불가): checksum 불일치, 스코프 미설치
 *   <li>error(skip만): 테이블·필드 없음, 참조 대상 없음, 스크립트 구문 오류
 *   <li>warning(accept/skip): 대상 레코드가 base 이후 변경됨(충돌), baseline protected 레코드 변경, 새로 공개되는 UI 페이지
 * </ul>
 */
@Component
class PreviewChecker {

  static final String ERROR = "error";
  static final String WARNING = "warning";
  static final String NONE = "";
  static final String SKIP = "skip";
  static final String ACCEPT_SKIP = "accept,skip";

  record Problem(UUID entry, String type, String code, Msg description, String allowed) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final ScriptRunner scripts;

  PreviewChecker(RecordService records, DictionaryService dictionary, ScriptRunner scripts) {
    this.records = records;
    this.dictionary = dictionary;
    this.scripts = scripts;
  }

  List<Problem> check(
      RecordContext system,
      JsonNode document,
      String scope,
      boolean scopeInstalled,
      List<RemoteEntry> entries) {
    List<Problem> out = new ArrayList<>();
    String declared = document.path("manifest").path("checksum").asString("");
    if (!PackageChecksum.compute(document).equals(declared)) {
      out.add(
          new Problem(null, ERROR, "CHECKSUM_MISMATCH", Msg.of("server.preview.checksum"), NONE));
    }

    // 패키지 안에서 새로 생기는 테이블·필드·레코드
    Set<String> newTables = new HashSet<>();
    Set<String> newFields = new HashSet<>();
    Set<UUID> packageIds = new HashSet<>();
    boolean scopeInPackage = false;
    for (RemoteEntry re : entries) {
      PackageEntry e = re.entry();
      packageIds.add(e.sysId());
      if (!PackageEntry.INSERT_OR_UPDATE.equals(e.action())) {
        continue;
      }
      switch (e.table()) {
        case "sys_db_object" -> newTables.add(e.payload().path("name").asString(""));
        case "sys_dictionary" ->
            newFields.add(
                e.payload().path("name").asString("")
                    + "."
                    + e.payload().path("element").asString(""));
        case "sys_scope" ->
            scopeInPackage |= scope.equals(e.payload().path("scope").asString(null));
        default -> {}
      }
    }
    if (!scopeInstalled && !scopeInPackage) {
      out.add(
          new Problem(
              null, ERROR, "SCOPE_NOT_INSTALLED", Msg.of("server.preview.scope", scope), NONE));
    }

    for (RemoteEntry re : entries) {
      PackageEntry e = re.entry();
      String label = e.table() + " " + e.sysId();
      Optional<TableMeta> meta = dictionary.table(system.tenant(), e.table());
      if (meta.isEmpty()) {
        if (!newTables.contains(e.table())) {
          out.add(
              new Problem(
                  re.id(),
                  ERROR,
                  "TABLE_MISSING",
                  Msg.of("server.preview.table", e.table()),
                  SKIP));
        }
        continue;
      }
      TableMeta table = meta.get();
      if (PackageEntry.INSERT_OR_UPDATE.equals(e.action())) {
        checkFields(re, table, newFields, out);
        checkReferences(system, re, table, packageIds, newTables, out);
        checkScripts(re, table, out);
      }
      Optional<RecordData> target = records.get(system, table.name(), e.sysId(), DisplayMode.FALSE);
      checkPublicPage(re, target, out);
      if (target.isEmpty()) {
        continue;
      }
      RecordData current = target.get();
      if (PackageEntry.INSERT_OR_UPDATE.equals(e.action())
          && UpdateSetPayloads.exportable(table, current).equals(e.payload())) {
        continue; // 이미 같은 상태
      }
      if ("protected".equals(current.get("sys_policy"))) {
        out.add(
            new Problem(
                re.id(),
                WARNING,
                "PROTECTED_RECORD",
                Msg.of("server.preview.protected", label),
                ACCEPT_SKIP));
      }
      Integer base = e.baseModCount();
      if (base == null || base != current.modCount()) {
        out.add(
            new Problem(
                re.id(),
                WARNING,
                "TARGET_MODIFIED",
                base == null
                    ? Msg.of("server.preview.exists", label)
                    : Msg.of("server.preview.modified", base, current.modCount(), label),
                ACCEPT_SKIP));
      }
    }
    return out;
  }

  /** 로그인 없이 볼 수 없던 페이지가 볼 수 있게 되는지 (P-20 §4.2). 이미 공개인 페이지의 내용 변경은 알리지 않는다 */
  private static void checkPublicPage(
      RemoteEntry re, Optional<RecordData> target, List<Problem> out) {
    PackageEntry e = re.entry();
    if (!"sys_ui_page".equals(e.table()) || !PackageEntry.INSERT_OR_UPDATE.equals(e.action())) {
      return;
    }
    boolean opens =
        "public".equals(e.payload().path("access").asString(""))
            && e.payload().path("active").asBoolean(true);
    boolean alreadyOpen =
        target
            .filter(t -> "public".equals(t.get("access")) && Boolean.TRUE.equals(t.get("active")))
            .isPresent();
    if (opens && !alreadyOpen) {
      out.add(
          new Problem(
              re.id(),
              WARNING,
              "PAGE_BECOMES_PUBLIC",
              Msg.of("server.preview.publicPage", e.payload().path("page_id").asString("")),
              ACCEPT_SKIP));
    }
  }

  private static void checkFields(
      RemoteEntry re, TableMeta table, Set<String> newFields, List<Problem> out) {
    for (String element : re.entry().payload().propertyNames()) {
      if (!table.has(element) && !newFields.contains(table.name() + "." + element)) {
        out.add(
            new Problem(
                re.id(),
                ERROR,
                "FIELD_MISSING",
                Msg.of("server.preview.field", table.name(), element),
                SKIP));
      }
    }
  }

  private void checkReferences(
      RecordContext system,
      RemoteEntry re,
      TableMeta table,
      Set<UUID> packageIds,
      Set<String> newTables,
      List<Problem> out) {
    JsonNode payload = re.entry().payload();
    // 필드 정의의 참조 테이블
    if ("sys_dictionary".equals(table.name())) {
      String ref = payload.path("reference").asString("");
      if (!ref.isEmpty()
          && dictionary.table(system.tenant(), ref).isEmpty()
          && !newTables.contains(ref)) {
        out.add(
            new Problem(
                re.id(),
                ERROR,
                "REFERENCE_MISSING",
                Msg.of("server.preview.referenceTable", ref),
                SKIP));
      }
    }
    for (FieldMeta f : table.allFields()) {
      if (!f.isReference() || f.reference() == null || f.isSystem()) {
        continue;
      }
      String value = payload.path(f.element()).asString("");
      UUID id;
      try {
        id = UUID.fromString(value);
      } catch (IllegalArgumentException ex) {
        continue;
      }
      if (packageIds.contains(id)) {
        continue;
      }
      boolean exists =
          dictionary.table(system.tenant(), f.reference()).isPresent()
              && records.get(system, f.reference(), id, DisplayMode.FALSE).isPresent();
      if (!exists) {
        out.add(
            new Problem(
                re.id(),
                ERROR,
                "REFERENCE_MISSING",
                Msg.of(
                    "server.preview.referenceRecord", table.name(), f.element(), f.reference(), id),
                SKIP));
      }
    }
  }

  private void checkScripts(RemoteEntry re, TableMeta table, List<Problem> out) {
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !ScriptSyntaxValidator.isJavaScript(f)) {
        continue;
      }
      JsonNode v = re.entry().payload().get(f.element());
      if (v == null || !v.isString() || v.asString().isBlank()) {
        continue;
      }
      for (ScriptRunner.SyntaxProblem p :
          scripts.validate(ScriptKind.forTable(table.name()), v.asString())) {
        out.add(
            new Problem(
                re.id(),
                ERROR,
                "SCRIPT_SYNTAX_ERROR",
                Msg.of(
                    "server.preview.script",
                    table.name(),
                    f.element(),
                    p.line(),
                    p.column(),
                    p.message()),
                SKIP));
      }
    }
  }
}

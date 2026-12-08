package com.vulnops.platform.dictionary.ddl;

import static com.vulnops.platform.record.query.QuerySqlTranslator.quote;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldAttributes;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.ValueConverter.ConversionException;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 쓰기 경로 4a단계: sys_db_object·sys_dictionary 레코드 변경 → 런타임 DDL (P-02). 레코드와 DDL은 같은 트랜잭션이라 오류 시 함께
 * 롤백된다 (PostgreSQL 트랜잭션 DDL).
 *
 * <p>파생 레코드(표준 컬럼 딕셔너리, 번호 규칙)는 레코드 엔진을 system 컨텍스트로 다시 호출해서 만든다 — 같은 경로로 컬럼이 추가된다. 테이블 삭제 시 그 테이블의
 * 딕셔너리·choice·번호 규칙도 레코드 엔진으로 지워 감사·Update Set에 DELETE로 남긴다 (운영 데이터인 번호 카운터만 직접 SQL).
 */
@Component
public class DictionaryWriteHandler implements SchemaWriteHook {

  static final String DB_OBJECT = "sys_db_object";
  static final String DICTIONARY = "sys_dictionary";
  private static final Pattern NUMBER_PREFIX = Pattern.compile("^[A-Z][A-Z0-9]{1,9}$");
  private static final int MAX_VARCHAR = 10_485_760;
  private static final String SQLSTATE_UNIQUE = "23505";

  /** 생성 후 바꿀 수 없는 sys_db_object 필드 */
  private static final List<String> TABLE_IMMUTABLE =
      List.of("name", "super_class", "is_extendable", "update_synch", "number_prefix");

  /** 생성 후 바꿀 수 없는 sys_dictionary 필드 */
  private static final List<String> FIELD_IMMUTABLE =
      List.of("name", "element", "internal_type", "reference");

  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;

  public DictionaryWriteHandler(
      DictionaryService dictionary, ObjectProvider<RecordService> records) {
    this.dictionary = dictionary;
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return DB_OBJECT.equals(table) || DICTIONARY.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (DB_OBJECT.equals(e.table().name())) {
      switch (e.operation()) {
        case CREATE -> beforeCreateTable(e);
        case WRITE -> rejectChanges(e, TABLE_IMMUTABLE);
        case DELETE -> beforeDropTable(e);
        default -> {}
      }
    } else {
      switch (e.operation()) {
        case CREATE -> beforeAddField(e);
        case WRITE -> beforeChangeField(e);
        default -> {}
      }
    }
  }

  @Override
  public void afterSave(Event e) {
    if (DB_OBJECT.equals(e.table().name())) {
      switch (e.operation()) {
        case CREATE -> createTable(e);
        case DELETE -> dropTable(e);
        default -> {}
      }
    } else {
      switch (e.operation()) {
        case CREATE -> addField(e);
        case WRITE -> changeField(e);
        default -> {}
      }
    }
  }

  /** 필드 삭제 = active=false (물리 컬럼 유지, P-02 §5) */
  @Override
  public Map<String, Object> deleteAsUpdate(Event e) {
    if (!DICTIONARY.equals(e.table().name())) {
      return null;
    }
    RecordData field = e.previous();
    if (tableDropped(e, str(field, "name"))) {
      return null; // 테이블과 함께 실제 삭제
    }
    String element = str(field, "element");
    if (element.isEmpty()) {
      throw RecordErrors.badRequest("TABLE_RECORD", Msg.of("server.dict.tableRecord"));
    }
    if (IdentifierRules.isStandard(element) || isProtected(field)) {
      throw RecordErrors.badRequest("PROTECTED_FIELD", Msg.of("server.dict.field.protectedDelete"));
    }
    return Map.of("active", false);
  }

  // ------------------------------------------------------------ sys_db_object

  private void beforeCreateTable(Event e) {
    RecordData t = e.current();
    String name = str(t, "name");
    IdentifierRules.checkTableName(name, scopeName(e.jdbc(), t), e.ctx().system());
    if (physicalTableExists(e.jdbc(), name)) {
      if (!e.ctx().system()) {
        throw fieldError("name", Msg.of("server.dict.table.exists"));
      }
      return; // 코어 테이블 자기 기술(패키지): DDL 없음
    }
    String prefix = (String) t.get("number_prefix");
    if (prefix != null && !NUMBER_PREFIX.matcher(prefix).matches()) {
      throw fieldError("number_prefix", Msg.of("server.dict.numberPrefix.format"));
    }
    if (t.get("super_class") instanceof UUID superId) {
      TableMeta parent =
          tableById(e.ctx(), superId)
              .orElseThrow(
                  () -> fieldError("super_class", Msg.of("server.dict.superClass.missing")));
      if (!parent.extendable()) {
        throw fieldError("super_class", Msg.of("server.dict.superClass.notExtendable"));
      }
      if (parent.hierarchy().size() + 1 > DictionaryService.MAX_DEPTH) {
        throw fieldError(
            "super_class", Msg.of("server.dict.superClass.depth", DictionaryService.MAX_DEPTH));
      }
      TableMeta root = dictionary.table(e.ctx().tenant(), parent.root()).orElseThrow();
      if (bool(t, "update_synch") != root.updateSynch()) {
        throw fieldError("update_synch", Msg.of("server.dict.updateSynch.mismatch"));
      }
    }
  }

  private void createTable(Event e) {
    RecordData t = e.current();
    String name = str(t, "name");
    if (physicalTableExists(e.jdbc(), name)) {
      return; // beforeCreateTable에서 system 컨텍스트의 코어 테이블로 확인됨
    }
    e.jdbc().sql(DdlGenerator.createTable(name)).update();
    // 사용자 작업에 딸린 쓰기: 같은 Update Set·스코프로 캡처되도록 사용자 컨텍스트를 유지한다
    RecordContext system = e.ctx().elevated();
    RecordService rs = records.getObject();
    Object scope = t.get("sys_scope");
    boolean root = !(t.get("super_class") instanceof UUID);
    String label = (String) t.get("label");

    insertField(
        rs, system, scope, t.sysId(), name, "", label, "collection", null, false, null, null);
    insertField(
        rs, system, scope, t.sysId(), name, "sys_id", "Sys ID", "GUID", null, true, null, null);
    if (root) {
      insertField(
          rs,
          system,
          scope,
          t.sysId(),
          name,
          "sys_created_on",
          "Created",
          "glide_date_time",
          null,
          true,
          null,
          null);
      insertField(
          rs,
          system,
          scope,
          t.sysId(),
          name,
          "sys_created_by",
          "Created by",
          "string",
          100,
          true,
          null,
          null);
      insertField(
          rs,
          system,
          scope,
          t.sysId(),
          name,
          "sys_updated_on",
          "Updated",
          "glide_date_time",
          null,
          true,
          null,
          null);
      insertField(
          rs,
          system,
          scope,
          t.sysId(),
          name,
          "sys_updated_by",
          "Updated by",
          "string",
          100,
          true,
          null,
          null);
      insertField(
          rs,
          system,
          scope,
          t.sysId(),
          name,
          "sys_mod_count",
          "Updates",
          "integer",
          null,
          true,
          "0",
          null);
      if (bool(t, "is_extendable")) {
        insertField(
            rs,
            system,
            scope,
            t.sysId(),
            name,
            "sys_class_name",
            "Class",
            "sys_class_name",
            80,
            true,
            name,
            null);
      }
      if (bool(t, "update_synch")) {
        insertField(
            rs,
            system,
            scope,
            t.sysId(),
            name,
            "sys_scope",
            "Application",
            "reference",
            null,
            true,
            null,
            "sys_scope");
        insertField(
            rs,
            system,
            scope,
            t.sysId(),
            name,
            "sys_update_name",
            "Update name",
            "string",
            250,
            true,
            null,
            null);
        insertField(
            rs,
            system,
            scope,
            t.sysId(),
            name,
            "sys_policy",
            "Protection policy",
            "choice",
            20,
            true,
            "",
            null);
        e.jdbc().sql(DdlGenerator.protectDeleteTrigger(name)).update();
      }
    }
    String prefix = (String) t.get("number_prefix");
    if (prefix != null) {
      TableMeta meta = dictionary.table(e.ctx().tenant(), name).orElseThrow();
      if (meta.activeField("number").isEmpty()) {
        insertField(
            rs, system, scope, t.sysId(), name, "number", "Number", "string", 40, false, null,
            null);
      }
      Map<String, Object> rule = new LinkedHashMap<>();
      rule.put("sys_id", SysIds.derived(t.sysId(), "sys_number").toString());
      rule.put("category", name);
      rule.put("prefix", prefix);
      rule.put("sys_scope", t.get("sys_scope"));
      rs.insert(system, "sys_number", rule);
    }
  }

  private void beforeDropTable(Event e) {
    String name = str(e.previous(), "name");
    if (isProtected(e.previous())) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "PROTECTED_RECORD", Msg.of("server.record.protected"));
    }
    boolean hasChildren =
        e.jdbc()
                .sql("SELECT count(*) FROM sys_db_object WHERE super_class = ?")
                .param(e.previous().sysId())
                .query(Long.class)
                .single()
            > 0;
    if (hasChildren) {
      throw new ApiException(
          HttpStatus.CONFLICT, "TABLE_HAS_CHILDREN", Msg.of("server.dict.table.hasChildren"));
    }
    if (physicalTableExists(e.jdbc(), name)
        && e.jdbc()
            .sql("SELECT EXISTS (SELECT 1 FROM " + quote(name) + ")")
            .query(Boolean.class)
            .single()) {
      throw new ApiException(
          HttpStatus.CONFLICT, "TABLE_NOT_EMPTY", Msg.of("server.dict.table.notEmpty"));
    }
  }

  private void dropTable(Event e) {
    String name = str(e.previous(), "name");
    if (physicalTableExists(e.jdbc(), name)) {
      e.jdbc().sql(DdlGenerator.dropTable(name)).update();
    }
    // 부속 메타데이터는 레코드 엔진으로 지운다 — 감사·Update Set 캡처(DELETE)가 남아야 이관 시 고아 레코드가 생기지 않는다
    RecordContext system = e.ctx().elevated();
    RecordService rs = records.getObject();
    for (String[] q :
        List.of(
            new String[] {"sys_choice", "SELECT sys_id FROM sys_choice WHERE name = ?"},
            // 필드 먼저, 테이블 레코드(element 빈 값)는 마지막
            new String[] {
              DICTIONARY,
              "SELECT sys_id FROM sys_dictionary WHERE name = ? ORDER BY element = '', element"
            },
            new String[] {"sys_number", "SELECT sys_id FROM sys_number WHERE category = ?"})) {
      for (UUID id : e.jdbc().sql(q[1]).param(name).query(UUID.class).list()) {
        rs.delete(system, q[0], id, null);
      }
    }
    // 현재 번호는 운영 데이터(캡처 대상 아님, RecordNumbering이 직접 증가)
    e.jdbc().sql("DELETE FROM sys_number_counter WHERE category = ?").param(name).update();
  }

  /** 테이블 삭제(dropTable)에 따른 딕셔너리 정리인지: 해당 테이블의 sys_db_object가 이미 없다 */
  private static boolean tableDropped(Event e, String table) {
    return e.jdbc()
            .sql("SELECT count(*) FROM sys_db_object WHERE name = ?")
            .param(table)
            .query(Long.class)
            .single()
        == 0;
  }

  // ------------------------------------------------------------ sys_dictionary

  private void beforeAddField(Event e) {
    RecordData f = e.current();
    checkAttributes(f);
    String tableName = str(f, "name");
    String element = str(f, "element");
    TableMeta table =
        dictionary
            .table(e.ctx().tenant(), tableName)
            .orElseThrow(() -> fieldError("name", Msg.of("server.dict.table.missing")));
    if (element.isEmpty()) {
      boolean exists =
          e.jdbc()
                  .sql("SELECT count(*) FROM sys_dictionary WHERE name = ? AND element = ''")
                  .param(tableName)
                  .query(Long.class)
                  .single()
              > 0;
      if (exists) {
        throw fieldError("element", Msg.of("server.dict.tableRecord.exists"));
      }
      return;
    }
    IdentifierRules.checkElement(element, e.ctx().system());
    if (!e.ctx().system() && isBaselineTable(e.jdbc(), tableName)) {
      // 코어 테이블에 추가하는 필드는 이후 코어 마이그레이션과 이름이 겹치지 않게 스코프 접두어를 쓴다
      String scope = scopeName(e.jdbc(), f);
      String prefix =
          IdentifierRules.GLOBAL_SCOPE.equals(scope) ? IdentifierRules.GLOBAL_PREFIX : scope + "_";
      if (!element.startsWith(prefix)) {
        throw fieldError("element", Msg.of("server.dict.field.prefix", prefix));
      }
    }
    // 상속 테이블의 sys_id는 조상과 같은 이름이 정상
    boolean inheritedSysId = "sys_id".equals(element) && table.hierarchy().size() > 1;
    if (!inheritedSysId && table.has(element)) {
      throw fieldError("element", Msg.of("server.dict.field.exists"));
    }
    for (TableMeta other : dictionary.tables(e.ctx().tenant()).values()) {
      boolean descendant = !other.name().equals(tableName) && other.hierarchy().contains(tableName);
      if (descendant
          && other.field(element).filter(x -> x.table().equals(other.name())).isPresent()) {
        throw fieldError("element", Msg.of("server.dict.field.existsInChild", other.name()));
      }
    }
    String internalType = (String) f.get("internal_type");
    Glide glide =
        glide(e.jdbc(), internalType)
            .orElseThrow(
                () -> fieldError("internal_type", Msg.of("server.dict.field.unknownType")));
    FieldType type = FieldType.of(internalType, glide.sqlType());
    if ("reference".equals(internalType)) {
      Object ref = f.get("reference");
      if (!(ref instanceof String r) || dictionary.table(e.ctx().tenant(), r).isEmpty()) {
        throw fieldError("reference", Msg.of("server.dict.reference.missing"));
      }
    }
    // varchar 길이는 딕셔너리에 확정 값으로 남긴다 (정합성 테스트: 딕셔너리 = 물리)
    if (type.hasColumn() && "varchar".equals(glide.sqlType())) {
      Integer len = (Integer) f.get("max_length");
      int effective =
          len != null
              ? len
              : glide.scalarLength() != null ? glide.scalarLength() : DdlGenerator.DEFAULT_VARCHAR;
      if (effective < 1 || effective > MAX_VARCHAR) {
        throw fieldError("max_length", Msg.of("server.dict.maxLength.min"));
      }
      f.put("max_length", effective);
    } else {
      f.put("max_length", null);
    }
    checkDefault(f, tableName, element, internalType, type);
    if (type.hasColumn()
        && !inheritedSysId
        && physicalColumnExists(e.jdbc(), tableName, element)
        && !e.ctx().system()) {
      throw fieldError("element", Msg.of("server.dict.field.columnExists"));
    }
  }

  private void addField(Event e) {
    RecordData f = e.current();
    String tableName = str(f, "name");
    String element = str(f, "element");
    if (element.isEmpty() || physicalColumnExists(e.jdbc(), tableName, element)) {
      return; // 테이블 레코드, CREATE TABLE이 만든 sys_id, 코어 자기 기술
    }
    String internalType = (String) f.get("internal_type");
    Glide glide = glide(e.jdbc(), internalType).orElseThrow();
    FieldType type = FieldType.of(internalType, glide.sqlType());
    if (!type.hasColumn()) {
      return;
    }
    JdbcClient jdbc = e.jdbc();
    jdbc.sql(
            DdlGenerator.addColumn(
                tableName, element, type, glide.sqlType(), (Integer) f.get("max_length")))
        .update();
    String defaultValue = (String) f.get("default_value");
    if (defaultValue != null && !defaultValue.isEmpty() && !IdentifierRules.isStandard(element)) {
      Object value =
          ValueConverter.convert(fieldMeta(tableName, element, internalType, type), defaultValue);
      String mark = type == FieldType.JSON ? "CAST(? AS jsonb)" : "?";
      jdbc.sql(
              "UPDATE "
                  + quote(tableName)
                  + " SET "
                  + quote(element)
                  + " = "
                  + mark
                  + " WHERE "
                  + quote(element)
                  + " IS NULL")
          .param(value)
          .update();
    }
    if (bool(f, "unique") && !IdentifierRules.isStandard(element)) {
      createUniqueIndex(jdbc, tableName, element);
    } else if ("reference".equals(internalType)) {
      jdbc.sql(DdlGenerator.createIndex(tableName, element, false)).update();
    }
    if (bool(f, "display")) {
      clearOtherDisplay(e.ctx(), jdbc, tableName, f.sysId());
    }
  }

  private void beforeChangeField(Event e) {
    rejectChanges(e, FIELD_IMMUTABLE);
    if (changed(e.previous(), e.current(), "attributes")) {
      checkAttributes(e.current());
    }
    RecordData prev = e.previous();
    RecordData cur = e.current();
    String element = str(prev, "element");
    boolean protectedField = IdentifierRules.isStandard(element) || isProtected(prev);
    if (protectedField && !e.ctx().system()) {
      if (!bool(cur, "active")) {
        throw fieldError("active", Msg.of("server.dict.field.protectedDeactivate"));
      }
      if (changed(prev, cur, "unique")) {
        throw fieldError("unique", Msg.of("server.dict.field.protectedUnique"));
      }
    }
    Integer before = (Integer) prev.get("max_length");
    Integer after = (Integer) cur.get("max_length");
    if (changed(prev, cur, "max_length")) {
      if (before == null || after == null || after < before) {
        throw fieldError("max_length", Msg.of("server.dict.maxLength.increaseOnly"));
      }
      if (after > MAX_VARCHAR) {
        throw fieldError("max_length", Msg.of("server.dict.maxLength.max"));
      }
    }
    if (changed(prev, cur, "default_value")) {
      String internalType = (String) prev.get("internal_type");
      String tableName = str(prev, "name");
      glide(e.jdbc(), internalType)
          .ifPresent(g ->
              checkDefault(
                  cur, tableName, element, internalType, FieldType.of(internalType, g.sqlType())));
    }
  }

  private void changeField(Event e) {
    RecordData prev = e.previous();
    RecordData cur = e.current();
    String tableName = str(prev, "name");
    String element = str(prev, "element");
    if (element.isEmpty()) {
      return;
    }
    JdbcClient jdbc = e.jdbc();
    if (changed(prev, cur, "max_length")
        && glide(jdbc, (String) prev.get("internal_type"))
            .map(g -> "varchar".equals(g.sqlType()))
            .orElse(false)) {
      jdbc.sql(DdlGenerator.widenVarchar(tableName, element, (Integer) cur.get("max_length")))
          .update();
    }
    if (changed(prev, cur, "unique") && !IdentifierRules.isStandard(element)) {
      if (bool(cur, "unique")) {
        createUniqueIndex(jdbc, tableName, element);
      } else {
        jdbc.sql(DdlGenerator.dropUniqueIndex(tableName, element)).update();
      }
    }
    if (changed(prev, cur, "display") && bool(cur, "display")) {
      clearOtherDisplay(e.ctx(), jdbc, tableName, prev.sysId());
    }
  }

  // ------------------------------------------------------------ helpers

  private static void insertField(
      RecordService rs,
      RecordContext system,
      Object scope,
      UUID tableSysId,
      String table,
      String element,
      String label,
      String internalType,
      Integer maxLength,
      boolean standard,
      String defaultValue,
      String reference) {
    Map<String, Object> v = new LinkedHashMap<>();
    // 자동 생성 레코드는 환경이 달라도 같은 sys_id (이관 시 패키지의 같은 레코드와 맞춰진다, P-07)
    v.put("sys_id", SysIds.derived(tableSysId, "sys_dictionary:" + element).toString());
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", label);
    v.put("internal_type", internalType);
    v.put("max_length", maxLength);
    v.put("reference", reference);
    v.put("mandatory", standard);
    v.put("read_only", standard);
    v.put("unique", "sys_id".equals(element));
    v.put("default_value", defaultValue);
    if (scope != null) {
      v.put("sys_scope", scope);
    }
    rs.insert(system, DICTIONARY, v);
  }

  /** 테이블당 display 필드는 하나 (P-02 §7) */
  private void clearOtherDisplay(RecordContext ctx, JdbcClient jdbc, String table, UUID self) {
    List<UUID> others =
        jdbc.sql(
                "SELECT sys_id FROM sys_dictionary WHERE name = ? AND display = true AND sys_id <> ?")
            .param(table)
            .param(self)
            .query(UUID.class)
            .list();
    RecordService rs = records.getObject();
    for (UUID id : others) {
      rs.update(ctx.elevated(), DICTIONARY, id, Map.of("display", false), null, false);
    }
  }

  private static void createUniqueIndex(JdbcClient jdbc, String table, String element) {
    try {
      jdbc.sql(DdlGenerator.createIndex(table, element, true)).update();
    } catch (DataAccessException ex) {
      if (SQLSTATE_UNIQUE.equals(sqlState(ex))) {
        throw fieldError("unique", Msg.of("server.dict.unique.duplicates"));
      }
      throw ex;
    }
  }

  private static void checkDefault(
      RecordData f, String table, String element, String internalType, FieldType type) {
    String dv = (String) f.get("default_value");
    if (dv == null || dv.isEmpty() || !type.hasColumn() || IdentifierRules.isStandard(element)) {
      return;
    }
    try {
      ValueConverter.convert(fieldMeta(table, element, internalType, type), dv);
    } catch (ConversionException ex) {
      throw fieldError("default_value", ex.msg());
    }
  }

  /** P-08 §4: 허용 키·값만 */
  private static void checkAttributes(RecordData f) {
    FieldAttributes.validate((String) f.get("attributes"))
        .ifPresent(message -> {
          throw fieldError("attributes", message);
        });
  }

  private static FieldMeta fieldMeta(
      String table, String element, String internalType, FieldType type) {
    return new FieldMeta(
        table,
        element,
        element,
        internalType,
        type,
        null,
        null,
        false,
        false,
        false,
        false,
        null,
        true,
        null);
  }

  private static void rejectChanges(Event e, List<String> immutable) {
    List<FieldError> errors = new ArrayList<>();
    for (String field : immutable) {
      if (changed(e.previous(), e.current(), field)) {
        errors.add(new FieldError(field, Msg.of("server.dict.immutable")));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static boolean changed(RecordData prev, RecordData cur, String field) {
    return RecordValidator.differs(prev.get(field), cur.get(field));
  }

  private Optional<TableMeta> tableById(RecordContext ctx, UUID id) {
    return dictionary.tables(ctx.tenant()).values().stream()
        .filter(t -> t.sysId().equals(id))
        .findFirst();
  }

  private static String scopeName(JdbcClient jdbc, RecordData record) {
    if (!(record.get("sys_scope") instanceof UUID scopeId)) {
      return IdentifierRules.GLOBAL_SCOPE;
    }
    return jdbc.sql("SELECT scope FROM sys_scope WHERE sys_id = ?")
        .param(scopeId)
        .query(String.class)
        .optional()
        .orElseThrow(() -> fieldError("sys_scope", Msg.of("server.dict.scope.missing")));
  }

  private static boolean physicalTableExists(JdbcClient jdbc, String table) {
    return jdbc.sql(
                """
                SELECT count(*) FROM information_schema.tables
                 WHERE table_schema = current_schema() AND table_name = ?
                """)
            .param(table)
            .query(Long.class)
            .single()
        > 0;
  }

  private static boolean physicalColumnExists(JdbcClient jdbc, String table, String column) {
    return jdbc.sql(
                """
                SELECT count(*) FROM information_schema.columns
                 WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?
                """)
            .param(table)
            .param(column)
            .query(Long.class)
            .single()
        > 0;
  }

  private static Optional<Glide> glide(JdbcClient jdbc, String internalType) {
    if (internalType == null) {
      return Optional.empty();
    }
    return jdbc.sql(
            "SELECT sql_type, scalar_length FROM sys_glide_object WHERE name = ? AND active = true")
        .param(internalType)
        .query(
            (rs, i) -> new Glide(rs.getString("sql_type"), (Integer) rs.getObject("scalar_length")))
        .optional();
  }

  private static boolean isBaselineTable(JdbcClient jdbc, String table) {
    return jdbc.sql("SELECT sys_policy FROM sys_db_object WHERE name = ?")
        .param(table)
        .query(String.class)
        .optional()
        .map("protected"::equals)
        .orElse(false);
  }

  private static boolean isProtected(RecordData record) {
    return "protected".equals(record.get("sys_policy"));
  }

  private static String str(RecordData r, String field) {
    Object v = r.get(field);
    return v == null ? "" : v.toString();
  }

  private static boolean bool(RecordData r, String field) {
    return Boolean.TRUE.equals(r.get(field));
  }

  private static ApiException fieldError(String field, Msg message) {
    return RecordErrors.validation(List.of(new FieldError(field, message)));
  }

  private static String sqlState(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql && sql.getSQLState() != null) {
        return sql.getSQLState();
      }
    }
    return null;
  }

  private record Glide(String sqlType, Integer scalarLength) {}
}

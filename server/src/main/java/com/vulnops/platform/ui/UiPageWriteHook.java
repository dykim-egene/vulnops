package com.vulnops.platform.ui;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.security.acl.AclRule;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * UI 페이지 저장 규칙 (P-20 §2·§4.1).
 *
 * <ul>
 *   <li>페이지 ID 형식, 앱 스코프 접두사, 만든 뒤 변경 금지, 내용 크기
 *   <li>만들면 그 페이지의 read ACL(Role {@code admin})을 같은 트랜잭션·같은 Update Set에 만든다. 기본값 {@code *}와 같은 권한이라
 *       {@code security_admin} 없이 만들어도 넓어지지 않는다
 *   <li>지우면 그 이름의 ACL도 지운다. 같은 ID로 다시 만들었을 때 이전 권한이 살아나지 않게 한다
 * </ul>
 */
@Component
class UiPageWriteHook implements SchemaWriteHook {

  static final Pattern PAGE_ID = Pattern.compile("^[a-z][a-z0-9_-]{1,79}$");
  static final int MAX_KB = 256;

  private static final String GLOBAL = "global";
  private static final String ACL = "sys_security_acl";
  private static final String ACL_ROLE = "sys_security_acl_role";

  private final ObjectProvider<RecordService> records;

  UiPageWriteHook(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return UiPageService.TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData page = e.current();
    List<FieldError> errors = new ArrayList<>();
    String id = (String) page.get("page_id");
    if (e.previous() != null && !Objects.equals(e.previous().get("page_id"), id)) {
      errors.add(new FieldError("page_id", Msg.of("server.ui.page.idChanged")));
    } else if (e.previous() == null) {
      pageId(e, id, errors);
    }
    for (String field : List.of("html", "css", "script")) {
      if (page.get(field) instanceof String s
          && s.getBytes(StandardCharsets.UTF_8).length > MAX_KB * 1024) {
        errors.add(new FieldError(field, Msg.of("server.ui.page.tooLong", MAX_KB)));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static void pageId(Event e, String id, List<FieldError> errors) {
    if (id == null || !PAGE_ID.matcher(id).matches()) {
      errors.add(new FieldError("page_id", Msg.of("server.ui.page.idFormat")));
      return;
    }
    String scope =
        e.jdbc()
            .sql("SELECT scope FROM sys_scope WHERE sys_id = ?")
            .param(e.current().get("sys_scope"))
            .query(String.class)
            .optional()
            .orElse(GLOBAL);
    if (GLOBAL.equals(scope)) {
      if (id.startsWith("x_")) {
        errors.add(new FieldError("page_id", Msg.of("server.ui.page.idGlobal")));
      }
    } else if (!id.startsWith(scope + "_")) {
      errors.add(new FieldError("page_id", Msg.of("server.ui.page.idScope", scope + "_")));
    }
  }

  @Override
  public void afterSave(Event e) {
    if (e.operation() == Operation.CREATE && !installing(e.ctx())) {
      createAcl(e);
    } else if (e.operation() == Operation.DELETE) {
      deleteAcls(e);
    }
  }

  /** 패키지·Update Set 적용은 캡처를 끄고 쓴다. 권한은 패키지에 든 ACL이 정하고, 없으면 {@code *}가 적용된다 */
  private static boolean installing(RecordContext ctx) {
    return ctx.captureMode() == CaptureMode.NONE;
  }

  private void createAcl(Event e) {
    String id = (String) e.current().get("page_id");
    if (!acls(e, id).isEmpty()) {
      return;
    }
    RecordService rs = records.getObject();
    RecordContext ctx = e.ctx().elevated();
    RecordData admin =
        rows(ctx, "sys_user_role", "name=" + AclEngine.ADMIN).stream().findFirst().orElseThrow();
    Map<String, Object> acl = new HashMap<>();
    acl.put("name", id);
    acl.put("type", AclRule.UI_PAGE);
    acl.put("operation", "read");
    acl.put("admin_overrides", true);
    acl.put("active", true);
    acl.put("sys_scope", e.current().get("sys_scope").toString());
    UUID created = rs.insert(ctx, ACL, acl).sysId();
    Map<String, Object> role = new HashMap<>();
    role.put("acl", created.toString());
    role.put("role", admin.sysId().toString());
    role.put("sys_scope", e.current().get("sys_scope").toString());
    rs.insert(ctx, ACL_ROLE, role);
  }

  private void deleteAcls(Event e) {
    RecordService rs = records.getObject();
    RecordContext ctx = e.ctx().elevated();
    for (RecordData acl : acls(e, (String) e.previous().get("page_id"))) {
      for (RecordData role : rows(ctx, ACL_ROLE, "acl=" + acl.sysId())) {
        rs.delete(ctx, ACL_ROLE, role.sysId(), null);
      }
      rs.delete(ctx, ACL, acl.sysId(), null);
    }
  }

  private List<RecordData> acls(Event e, String pageId) {
    return rows(e.ctx().elevated(), ACL, "type=" + AclRule.UI_PAGE + "^name=" + pageId);
  }

  private List<RecordData> rows(RecordContext ctx, String table, String query) {
    return records
        .getObject()
        .query(ctx, table, EncodedQuery.parse(query), RecordService.MAX_LIMIT, 0, DisplayMode.FALSE)
        .rows();
  }
}

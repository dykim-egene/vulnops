package com.vulnops.platform.event;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 이벤트 등록부·스크립트 액션의 저장 검증 (P-12 §A.7) */
@Component
public class EventWriteHook implements SchemaWriteHook {

  private static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)*$");

  @Override
  public boolean supports(String table) {
    return EventService.REGISTER.equals(table) || ScriptActionJob.TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    boolean register = EventService.REGISTER.equals(e.table().name());
    String field = register ? "name" : "event_name";
    if (!NAME.matcher(text(r, field)).matches()) {
      errors.add(new FieldError(field, Msg.of("server.event.name")));
    }
    if (!register && !text(r, "condition").isBlank() && text(r, "table_name").isBlank()) {
      errors.add(new FieldError("table_name", Msg.of("server.event.conditionTable")));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static String text(RecordData r, String field) {
    return r.get(field) instanceof String s ? s : "";
  }
}

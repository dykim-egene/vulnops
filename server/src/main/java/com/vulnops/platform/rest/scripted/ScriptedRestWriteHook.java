package com.vulnops.platform.rest.scripted;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Scripted REST 메타데이터 저장 검사 (P-10 §3.1): api_id·버전·메서드·경로 형식, operation 스코프 = definition 스코프. 오류는
 * 400 {@code errors[].field}. 스크립트 구문 검사는 {@code ScriptSyntaxValidator}(422)가 한다.
 */
@Component
public class ScriptedRestWriteHook implements SchemaWriteHook {

  private final ObjectProvider<RecordService> records;

  public ScriptedRestWriteHook(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return ScriptedRestCache.DEFINITION.equals(table) || ScriptedRestCache.OPERATION.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    if (ScriptedRestCache.DEFINITION.equals(e.table().name())) {
      String apiId = (String) r.get("api_id");
      if (apiId == null || !RestRoutes.API_ID.matcher(apiId).matches()) {
        errors.add(new FieldError("api_id", "소문자·숫자·_·-만 쓸 수 있습니다 (80자 이하, 첫 글자는 소문자·숫자)"));
      }
      version(r, "default_version", errors);
    } else {
      if (!RestRoutes.METHODS.contains((String) r.get("http_method"))) {
        errors.add(new FieldError("http_method", "GET/POST/PUT/PATCH/DELETE 중 하나여야 합니다"));
      }
      if (RestRoutes.parsePath((String) r.get("relative_path")).isEmpty()) {
        errors.add(
            new FieldError(
                "relative_path", "/로 시작하고 세그먼트는 영문·숫자·._~- 또는 {이름} 형식이어야 합니다 (경로 변수 이름 중복 불가)"));
      }
      version(r, "version", errors);
      sameScope(e, r).ifPresent(errors::add);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static void version(RecordData r, String field, List<FieldError> errors) {
    String v = (String) r.get(field);
    if (v == null || !RestRoutes.VERSION.matcher(v).matches()) {
      errors.add(new FieldError(field, "v1, v2 … 형식이어야 합니다"));
    }
  }

  /** operation의 스코프는 definition 스코프와 같아야 한다 (실행·include 검색·Update Set 캡처 기준이 하나가 되도록) */
  private Optional<FieldError> sameScope(Event e, RecordData r) {
    Object definition = r.get("web_service_definition");
    if (!(definition instanceof UUID id)) {
      return Optional.empty(); // 필수·참조 검사는 딕셔너리 검증이 한다
    }
    Optional<RecordData> def =
        records
            .getObject()
            .get(
                RecordContext.system(e.ctx().tenant()),
                ScriptedRestCache.DEFINITION,
                id,
                DisplayMode.FALSE);
    if (def.isPresent() && !Objects.equals(def.get().get("sys_scope"), r.get("sys_scope"))) {
      return Optional.of(
          new FieldError("web_service_definition", "Scripted REST API와 같은 애플리케이션 스코프에서 만들어야 합니다"));
    }
    return Optional.empty();
  }
}

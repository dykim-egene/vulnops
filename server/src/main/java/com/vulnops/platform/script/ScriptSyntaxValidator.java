package com.vulnops.platform.script;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldAttributes;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 스크립트 저장 시 구문 검사 (P-06 §4). {@code internal_type=script} 필드와 condition 필드의 {@code javascript:} 동적
 * 값이 바뀌면 컴파일해 보고, 실패하면 422 SCRIPT_SYNTAX_ERROR + {@code errors[].field}(줄·열 포함)로 저장을 거부한다. Package
 * Loader 적용도 같은 경로라 패키지 안의 스크립트도 Commit 전에 검사된다 (security.md).
 */
@Component
public class ScriptSyntaxValidator implements SchemaWriteHook {

  static final String SCRIPT_TYPE = "script";
  static final String CONDITIONS_TYPE = "conditions";

  private final ScriptRunner runner;

  public ScriptSyntaxValidator(ScriptRunner runner) {
    this.runner = runner;
  }

  /** 구문을 검사할 필드인지. script 타입이라도 {@code language=html|css}이면 JavaScript가 아니다 (P-20 §2) */
  public static boolean isJavaScript(FieldMeta f) {
    return SCRIPT_TYPE.equals(f.internalType())
        && "javascript".equals(f.attributes().getOrDefault(FieldAttributes.LANGUAGE, "javascript"));
  }

  @Override
  public boolean supports(String table) {
    return true;
  }

  @Override
  public void beforeSave(Event event) {
    if (event.operation() == Operation.DELETE || event.current() == null) {
      return;
    }
    List<FieldError> errors = new ArrayList<>();
    for (FieldMeta f : event.table().allFields()) {
      boolean script = isJavaScript(f);
      boolean conditions = CONDITIONS_TYPE.equals(f.internalType());
      if (!f.active() || (!script && !conditions)) {
        continue;
      }
      if (!(event.current().get(f.element()) instanceof String value) || value.isBlank()) {
        continue;
      }
      if (event.previous() != null
          && !RecordValidator.differs(event.previous().get(f.element()), value)) {
        continue;
      }
      List<ScriptRunner.SyntaxProblem> problems =
          script
              ? runner.validate(ScriptKind.forTable(event.table().name()), value)
              : runner.validateCondition(value);
      for (ScriptRunner.SyntaxProblem p : problems) {
        errors.add(
            new FieldError(
                f.element(), Msg.of("server.script.position", p.line(), p.column(), p.message())));
      }
    }
    if (!errors.isEmpty()) {
      throw new ApiException(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "SCRIPT_SYNTAX_ERROR",
          Msg.of("server.script.syntax"),
          errors);
    }
  }
}

package com.vulnops.platform.script;

import com.vulnops.platform.record.RecordService;
import java.util.Optional;
import org.graalvm.polyglot.Value;

/** 스크립트 API 객체({@code platform/script/api})가 쓰는 플랫폼 기능 */
public interface ScriptHost {

  RecordService records();

  /** include() — 스코프·접근·순환 검사 후 내보낸 값 */
  Value include(String name);

  /** System Property 값 (없으면 empty) */
  Optional<String> property(String name);
}

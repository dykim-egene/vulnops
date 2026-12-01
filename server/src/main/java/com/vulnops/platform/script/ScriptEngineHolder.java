package com.vulnops.platform.script;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Source;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * GraalJS 공유 Engine과 Context 생성 (ADR-003). Engine은 파싱 결과(Source 캐시)를 공유하고, 실행마다 새 Context를 만든다.
 *
 * <p>Context: {@link SandboxPolicy#CONSTRAINED} — 호스트 클래스 조회·리플렉션·파일·프로세스·스레드·네이티브 접근 불가, 호스트 객체는
 * {@code @HostAccess.Export} 메서드만. 추가로 {@code load}·{@code print} 전역을 없애고 문장 수를 제한한다. 시간 제한은 감시
 * 스케줄러가 {@code close(true)}로 끊는다.
 */
@Component
public class ScriptEngineHolder implements DisposableBean {

  static final String LANGUAGE = "js";

  private final Engine engine;
  private final ScheduledExecutorService watchdog;
  private final ResourceLimits limits;
  private final Source prelude;

  public ScriptEngineHolder(ScriptProperties properties) {
    this.engine =
        Engine.newBuilder(LANGUAGE)
            .sandbox(SandboxPolicy.CONSTRAINED)
            .out(OutputStream.nullOutputStream())
            .err(OutputStream.nullOutputStream())
            .option("engine.WarnInterpreterOnly", "false")
            .build();
    this.watchdog =
        Executors.newSingleThreadScheduledExecutor(r -> {
          Thread t = new Thread(r, "script-watchdog");
          t.setDaemon(true);
          return t;
        });
    this.limits =
        ResourceLimits.newBuilder().statementLimit(properties.statementLimit(), null).build();
    this.prelude =
        Source.newBuilder(LANGUAGE, resource("/script/prelude.js"), "prelude.js").buildLiteral();
  }

  public Context newContext() {
    return Context.newBuilder(LANGUAGE)
        .engine(engine)
        .sandbox(SandboxPolicy.CONSTRAINED)
        .allowHostAccess(HostAccess.CONSTRAINED)
        .out(OutputStream.nullOutputStream())
        .err(OutputStream.nullOutputStream())
        .option("js.load", "false")
        .option("js.print", "false")
        .resourceLimits(limits)
        .build();
  }

  public ScheduledExecutorService watchdog() {
    return watchdog;
  }

  public Source prelude() {
    return prelude;
  }

  @Override
  public void destroy() {
    watchdog.shutdownNow();
    engine.close(true);
  }

  private static String resource(String path) {
    try (InputStream in = ScriptEngineHolder.class.getResourceAsStream(path)) {
      if (in == null) {
        throw new IllegalStateException("missing " + path);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}

package com.vulnops.platform.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Source;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** ADR-003 PoC: GraalJS Community + SandboxPolicy.CONSTRAINED가 표준 OpenJDK 21에서 요구 수준을 만족하는지 확인. */
class ScriptSandboxPocTests {

  static Engine engine;
  static ScheduledExecutorService watchdog;

  @BeforeAll
  static void setUp() {
    engine =
        Engine.newBuilder("js")
            .sandbox(SandboxPolicy.CONSTRAINED)
            .out(new ByteArrayOutputStream())
            .err(new ByteArrayOutputStream())
            .option("engine.WarnInterpreterOnly", "false")
            .build();
    watchdog = Executors.newSingleThreadScheduledExecutor();
  }

  @AfterAll
  static void tearDown() {
    watchdog.shutdownNow();
    engine.close();
  }

  private Context newContext() {
    return Context.newBuilder("js")
        .engine(engine)
        .sandbox(SandboxPolicy.CONSTRAINED)
        .out(new ByteArrayOutputStream())
        .err(new ByteArrayOutputStream())
        .option("js.load", "false")
        .option("js.print", "false")
        .build();
  }

  private String eval(String script) {
    try (Context ctx = newContext()) {
      return ctx.eval(Source.create("js", script)).toString();
    }
  }

  @Test
  void evaluatesPlainScript() {
    assertThat(eval("class A { static f(x) { return x * 2; } }; A.f(21)")).isEqualTo("42");
  }

  @Test
  void javaTypeIsUnavailable() {
    assertThat(eval("typeof Java === 'undefined' || typeof Java.type !== 'function'"))
        .isEqualTo("true");
    assertThatThrownBy(() -> eval("Java.type('java.lang.Runtime').getRuntime().exec('id')"))
        .isInstanceOf(PolyglotException.class);
  }

  @Test
  void noHostGlobals() {
    assertThat(
            eval(
                "[typeof Packages, typeof java, typeof load, typeof require, typeof Polyglot,"
                    + " typeof print, typeof quit, typeof readFile].join(',')"))
        .doesNotContain("function", "object");
  }

  @Test
  void fileLoadIsBlocked() {
    try (Context ctx =
        Context.newBuilder("js")
            .engine(engine)
            .sandbox(SandboxPolicy.CONSTRAINED)
            .out(new ByteArrayOutputStream())
            .err(new ByteArrayOutputStream())
            .build()) {
      assertThatThrownBy(() -> ctx.eval("js", "load('/etc/passwd')"))
          .isInstanceOf(PolyglotException.class);
    }
  }

  @Test
  void infiniteLoopIsCancelled() {
    long start = System.nanoTime();
    Context ctx = newContext();
    var task = watchdog.schedule(() -> ctx.close(true), 500, TimeUnit.MILLISECONDS);
    assertThatThrownBy(() -> ctx.eval("js", "while (true) {}"))
        .isInstanceOfSatisfying(PolyglotException.class, e -> assertThat(e.isCancelled()).isTrue());
    task.cancel(false);
    assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(3000);
  }

  @Test
  void statementLimitStopsRunaway() {
    var limits =
        org.graalvm.polyglot.ResourceLimits.newBuilder().statementLimit(100_000, null).build();
    try (Context ctx =
        Context.newBuilder("js")
            .engine(engine)
            .sandbox(SandboxPolicy.CONSTRAINED)
            .out(new ByteArrayOutputStream())
            .err(new ByteArrayOutputStream())
            .resourceLimits(limits)
            .build()) {
      assertThatThrownBy(() -> ctx.eval("js", "for(;;){}"))
          .isInstanceOfSatisfying(
              PolyglotException.class, e -> assertThat(e.isResourceExhausted()).isTrue());
    } catch (PolyglotException | IllegalStateException ignored) {
      // close 시 cancelled 예외 가능
    }
  }

  @Test
  void syntaxErrorHasLocation() {
    try (Context ctx = newContext()) {
      assertThatThrownBy(() -> ctx.parse(Source.create("js", "var a = ;\n")))
          .isInstanceOfSatisfying(
              PolyglotException.class,
              e -> {
                assertThat(e.isSyntaxError()).isTrue();
                assertThat(e.getSourceLocation().getStartLine()).isEqualTo(1);
              });
    }
  }

  @Test
  void measuresInterpreterSpeed() {
    long start = System.nanoTime();
    eval("let s=0; for (let i=0;i<1000000;i++){ s+=i; } s");
    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    System.out.println("POC interpreter 1e6 loop ms=" + ms);
    long ctxStart = System.nanoTime();
    for (int i = 0; i < 100; i++) eval("1+1");
    System.out.println(
        "POC context create+eval avg ms="
            + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ctxStart) / 100.0);
  }
}

package com.vulnops.platform.script;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;

/**
 * 한 스레드의 최상위 스크립트 실행 (P-06). 최상위 실행이 Context 하나를 열고, 그 안에서 레코드 엔진을 거쳐 다시 실행되는 BR·include·ACL
 * script는 같은 Context·시간 제한·로그 버퍼를 공유한다. 최상위 실행이 끝나면 Context를 닫고 로그를 syslog에 쓴다.
 */
public final class ScriptExecution {

  private static final ThreadLocal<ScriptExecution> CURRENT = new ThreadLocal<>();

  /** 실행 중인 스크립트 (로그 출처, 스코프 판단) */
  public record Frame(String source, String table, UUID sysId, String scope, RecordContext ctx) {}

  private final Context context;
  private final TenantKey tenant;
  private final Deque<Frame> frames = new ArrayDeque<>();
  private final Deque<String> includeStack = new ArrayDeque<>();
  private final Map<String, Value> includes = new HashMap<>();
  private final List<SyslogWriter.Entry> logs = new ArrayList<>();
  private final List<String> errorMessages = new ArrayList<>();
  private Value api;
  private ScheduledFuture<?> watchdog;
  private volatile boolean timedOut;
  private long deadlineNanos = Long.MAX_VALUE;
  private Duration timeout = Duration.ZERO;
  private int outboundCalls;
  private boolean outboundDenied;
  private boolean logsTruncated;
  private boolean timeoutLogged;
  private final Set<Throwable> logged = Collections.newSetFromMap(new IdentityHashMap<>());

  ScriptExecution(Context context, TenantKey tenant) {
    this.context = context;
    this.tenant = tenant;
  }

  static ScriptExecution current() {
    return CURRENT.get();
  }

  /** 실행 중인 스크립트가 있으면 그 실행 (스크립트 API 전용) */
  public static ScriptExecution active() {
    ScriptExecution ex = CURRENT.get();
    if (ex == null) {
      throw new IllegalStateException("no script execution");
    }
    return ex;
  }

  void bind() {
    CURRENT.set(this);
  }

  void unbind() {
    CURRENT.remove();
  }

  public Context context() {
    return context;
  }

  public TenantKey tenant() {
    return tenant;
  }

  /** 현재 프레임의 실행 사용자. 스크립트의 모든 레코드 접근은 이 컨텍스트의 ACL을 받는다. */
  public RecordContext ctx() {
    return frames.peek().ctx();
  }

  public Frame frame() {
    return frames.peek();
  }

  public String scope() {
    Frame f = frames.peek();
    return f == null || f.scope() == null ? "global" : f.scope();
  }

  int depth() {
    return frames.size();
  }

  /** 실행 중인 BR 프레임 수 (재귀 방지, P-06 §3) */
  int businessRuleDepth() {
    int n = 0;
    for (Frame f : frames) {
      if ("sys_script".equals(f.table())) {
        n++;
      }
    }
    return n;
  }

  /** 처음 기록하는 예외면 true (중첩 프레임이 같은 예외를 다시 기록하지 않도록) */
  boolean markLogged(Throwable t) {
    return logged.add(t);
  }

  boolean markTimeoutLogged() {
    if (timeoutLogged) {
      return false;
    }
    timeoutLogged = true;
    return true;
  }

  void push(Frame frame) {
    frames.push(frame);
  }

  void pop() {
    frames.pop();
  }

  Deque<String> includeStack() {
    return includeStack;
  }

  Map<String, Value> includes() {
    return includes;
  }

  /** prelude가 돌려준 내부 함수들 (wrap, newObject, stringify, parse) */
  public Value api() {
    return api;
  }

  void api(Value api) {
    this.api = api;
  }

  void watchdog(ScheduledFuture<?> watchdog) {
    this.watchdog = watchdog;
  }

  ScheduledFuture<?> watchdog() {
    return watchdog;
  }

  void deadline(long deadlineNanos, Duration timeout) {
    this.deadlineNanos = deadlineNanos;
    this.timeout = timeout;
  }

  Duration timeout() {
    return timeout;
  }

  /** 실행 시간 제한까지 남은 시간 (Outbound 호출 timeout 상한, P-10 §6.6) */
  public long remainingMillis() {
    return Math.max(0, (deadlineNanos - System.nanoTime()) / 1_000_000);
  }

  /** 외부 호출을 막는다 (워크플로우 스크립트 스텝: 외부 호출은 REST 스텝으로, P-13 §7.1) */
  public void denyOutbound() {
    outboundDenied = true;
  }

  public boolean outboundDenied() {
    return outboundDenied;
  }

  /** 이번 실행의 Outbound 호출 수를 하나 올리고 그 값을 돌려준다 */
  public int nextOutboundCall() {
    return ++outboundCalls;
  }

  void markTimedOut() {
    timedOut = true;
  }

  boolean timedOut() {
    return timedOut;
  }

  public void log(SyslogWriter.Level level, String message) {
    if (logs.size() >= SyslogWriter.MAX_ENTRIES) {
      logsTruncated = true;
      return;
    }
    Frame f = frames.peek();
    logs.add(
        new SyslogWriter.Entry(
            level,
            f == null ? "script" : f.source(),
            f == null ? null : f.table(),
            f == null ? null : f.sysId(),
            message));
  }

  List<SyslogWriter.Entry> logs() {
    if (logsTruncated) {
      List<SyslogWriter.Entry> out = new ArrayList<>(logs);
      out.add(
          new SyslogWriter.Entry(
              SyslogWriter.Level.WARN,
              "script",
              null,
              null,
              "Too many log entries; some were dropped"));
      return out;
    }
    return logs;
  }

  public void addErrorMessage(String message) {
    if (errorMessages.size() < 20) {
      errorMessages.add(message);
    }
  }

  List<String> errorMessages() {
    return errorMessages;
  }
}

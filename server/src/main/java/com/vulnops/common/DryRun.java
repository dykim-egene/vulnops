package com.vulnops.common;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 항상 롤백하는 시험 실행 (워크플로우 모의 실행, P-13 §10). 실행하는 동안 외부로 나가는 일(Outbound REST·메일·작업)을 보내지 않고 여기에 적는다.
 * 데이터는 호출한 쪽의 트랜잭션을 롤백해서 되돌린다.
 *
 * <p>같은 스레드에서만 유효하다. 실행 중에 다른 스레드로 넘기는 일(커밋 후 작업)은 커밋이 없으므로 생기지 않는다.
 */
public final class DryRun {

  /**
   * 보내지 않은 일 하나
   *
   * @param kind {@code outbound}, {@code email}, {@code job}
   */
  public record Effect(String kind, String target, String summary) {}

  private static final ThreadLocal<List<Effect>> CURRENT = new ThreadLocal<>();

  /** 외부 호출을 가짜 응답 대신 오류로 막는 시험 실행 (데이터 가져오기 미리 실행, P-14 §5.4) */
  private static final ThreadLocal<Boolean> BLOCK_OUTBOUND = new ThreadLocal<>();

  private DryRun() {}

  public static boolean active() {
    return CURRENT.get() != null;
  }

  /** 외부 호출을 오류로 막아야 하는지 */
  public static boolean outboundBlocked() {
    return active() && BLOCK_OUTBOUND.get() != null;
  }

  /** {@link #run}과 같고, 외부 호출은 가짜 응답이 아니라 {@code NOT_ALLOWED}로 막는다 */
  public static <T> T runBlockingOutbound(List<Effect> sink, Supplier<T> work) {
    Boolean previous = BLOCK_OUTBOUND.get();
    BLOCK_OUTBOUND.set(Boolean.TRUE);
    try {
      return run(sink, work);
    } finally {
      if (previous == null) {
        BLOCK_OUTBOUND.remove();
      }
    }
  }

  /** 시험 실행 중이면 보내지 않은 일을 적는다 */
  public static void note(String kind, String target, String summary) {
    List<Effect> effects = CURRENT.get();
    if (effects != null) {
      effects.add(new Effect(kind, target, summary));
    }
  }

  /** work를 시험 실행으로 돌리고 적힌 일을 sink에 모은다. 롤백은 호출자 몫이다 */
  public static <T> T run(List<Effect> sink, Supplier<T> work) {
    List<Effect> previous = CURRENT.get();
    List<Effect> effects = new ArrayList<>();
    CURRENT.set(effects);
    try {
      return work.get();
    } finally {
      sink.addAll(effects);
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    }
  }
}

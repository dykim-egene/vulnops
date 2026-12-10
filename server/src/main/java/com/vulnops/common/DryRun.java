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

  private DryRun() {}

  public static boolean active() {
    return CURRENT.get() != null;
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

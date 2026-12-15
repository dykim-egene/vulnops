package com.vulnops.common;

import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 워크플로우 실제 실행 시험(P-13 M8.4e-2b)이 보내는 메일의 수신자 바꾸기. 표시가 있는 동안 등록하는 메일은 모두 이 사용자에게 가고, 등록하는 작업은 표시를 이어
 * 받는다({@code sys_job.mail_to}).
 *
 * <p>커밋 후에 메일을 등록하는 기능(결재 알림 등)도 바꾸도록 트랜잭션 안에서 켠 표시는 트랜잭션이 끝날 때 지운다.
 */
public final class MailRedirect {

  private static final ThreadLocal<UUID> USER = new ThreadLocal<>();

  private MailRedirect() {}

  /** 지금 메일을 받을 사용자 (바꾸지 않으면 null) */
  public static UUID current() {
    return USER.get();
  }

  /** 현재 트랜잭션이 끝날 때까지 켠다 (트랜잭션이 없으면 호출자가 {@link #run}을 쓴다). 이미 켜 있으면 그대로 둔다 */
  public static void bindToTransaction(UUID user) {
    if (user == null || USER.get() != null) {
      return;
    }
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      throw new IllegalStateException("No transaction to bind the mail redirect to");
    }
    USER.set(user);
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            USER.remove();
          }
        });
  }

  /** 작업 하나를 처리하는 동안 켠다 (커밋 후 처리까지 포함) */
  public static void run(UUID user, Runnable work) {
    if (user == null || USER.get() != null) {
      work.run();
      return;
    }
    USER.set(user);
    try {
      work.run();
    } finally {
      USER.remove();
    }
  }
}

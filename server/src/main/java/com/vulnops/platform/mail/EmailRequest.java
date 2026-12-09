package com.vulnops.platform.mail;

import java.util.UUID;

/**
 * 보낼 메일 한 통. 수신자마다 하나씩 만든다.
 *
 * @param source 메일을 만든 기능 ({@code sys_email.source})
 * @param notification 메일을 만든 알림 (없으면 null)
 * @param tableName 대상 레코드의 테이블 (없으면 null)
 * @param html 정제한 HTML 본문
 */
public record EmailRequest(
    String source,
    UUID notification,
    String tableName,
    UUID document,
    UUID recipient,
    String address,
    String subject,
    String html,
    String text) {}

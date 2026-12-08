package com.vulnops.platform.i18n;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 오류 응답을 만드는 중에 쓰므로 번역 조회가 실패해도 원래 오류를 가리지 않는다 */
@Component
class RequestMessageResolver implements MessageResolver {

  private static final Logger log = LoggerFactory.getLogger(RequestMessageResolver.class);

  private final TranslationService translations;

  RequestMessageResolver(TranslationService translations) {
    this.translations = translations;
  }

  @Override
  public String resolve(Msg message) {
    if (message.key() == null || AuthenticatedUser.current().isEmpty()) {
      return message.english();
    }
    try {
      return translations.message(RecordContext.currentUser(), message);
    } catch (RuntimeException e) {
      log.warn("Message translation failed: {}", e.getClass().getSimpleName());
      return message.english();
    }
  }
}

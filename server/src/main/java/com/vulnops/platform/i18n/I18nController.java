package com.vulnops.platform.i18n;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import tools.jackson.databind.json.JsonMapper;

/** 화면 문구 API (P-19 §4). 언어는 로그인한 사용자 기준이며 파라미터로 받지 않는다. */
@RestController
@RequestMapping("/api/v1/i18n")
public class I18nController {

  private final TranslationService translations;
  private final JsonMapper json;

  public I18nController(TranslationService translations, JsonMapper json) {
    this.translations = translations;
    this.json = json;
  }

  @GetMapping("/messages")
  ResponseEntity<ApiResult<TranslationService.ClientMessages>> messages(WebRequest request) {
    TranslationService.ClientMessages body =
        translations.clientMessages(RecordContext.currentUser());
    String etag = "\"" + sha256(json.writeValueAsString(body)) + "\"";
    // 사용자마다 다른 응답이므로 공유 캐시에 남기지 않고, 브라우저는 매번 재검증한다
    CacheControl cache = CacheControl.noCache().cachePrivate();
    if (request.checkNotModified(etag)) {
      return ResponseEntity.status(304).eTag(etag).cacheControl(cache).build();
    }
    return ResponseEntity.ok().eTag(etag).cacheControl(cache).body(ApiResult.of(body));
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

package com.vulnops.platform.updateset;

import com.vulnops.platform.record.RecordContext;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

/** 앱 패키지 Export (P-07 §5). 결과 파일은 {@code resources/packages/}에 넣어 Package Loader로 설치한다. */
@RestController
@RequestMapping("/api/v1/package")
public class PackageController {

  private final UpdateSetExportService exports;

  public PackageController(UpdateSetExportService exports) {
    this.exports = exports;
  }

  @GetMapping("/{scope}/export")
  ResponseEntity<String> export(@PathVariable String scope, @RequestParam String version) {
    ObjectNode doc = exports.exportApplication(RecordContext.currentUser(), scope, version);
    String file = scope + "-" + version + ".json";
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(file, StandardCharsets.UTF_8)
                .build()
                .toString())
        .body(UpdateSetPayloads.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc));
  }
}

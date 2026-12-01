package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.updateset.CurrentUpdateSetResolver.UpdateSetRef;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 현재 Update Set API (P-07 §6, P-03 §8). M4에서 나머지 Update Set API를 추가한다. */
@RestController
@RequestMapping("/api/v1/updateset")
public class UpdateSetController {

  private final UpdateSetService updateSets;

  public UpdateSetController(UpdateSetService updateSets) {
    this.updateSets = updateSets;
  }

  record SetCurrentRequest(String sysId) {}

  @GetMapping("/current")
  Map<String, Object> current() {
    RecordContext ctx = RecordContext.currentUser();
    return result(updateSets.current(ctx).orElse(null));
  }

  @PutMapping("/current")
  Map<String, Object> setCurrent(@RequestBody SetCurrentRequest body) {
    RecordContext ctx = RecordContext.currentUser();
    UUID sysId;
    try {
      sysId = UUID.fromString(body == null || body.sysId() == null ? "" : body.sysId());
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_FAILED",
          "sysId가 올바르지 않습니다",
          List.of(new ApiException.FieldError("sysId", "UUID 형식이어야 합니다")));
    }
    return result(updateSets.setCurrent(ctx, sysId));
  }

  private static Map<String, Object> result(UpdateSetRef set) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("sysId", set == null ? null : set.sysId().toString());
    out.put("name", set == null ? null : set.name());
    out.put("state", set == null ? null : set.state());
    out.put("application", set == null ? null : set.application().toString());
    return Map.of("result", out);
  }
}

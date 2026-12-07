package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 내비게이터 메뉴 트리 (P-09 §3 표시 규칙, §4). Role 판단은 서버에서만 한다. */
@Service
public class NavigatorService {

  static final String ADMIN = "admin";

  public record Module(
      @JsonProperty("sys_id") String sysId,
      String title,
      @JsonProperty("link_type") String linkType,
      String table,
      String filter,
      String view,
      String url,
      String target,
      String hint) {}

  public record Application(
      @JsonProperty("sys_id") String sysId, String title, String hint, List<Module> modules) {}

  public record Tree(List<Application> applications) {}

  private final UiMetadataCache cache;
  private final DictionaryService dictionary;
  private final TranslationService translations;

  public NavigatorService(
      UiMetadataCache cache, DictionaryService dictionary, TranslationService translations) {
    this.translations = translations;
    this.cache = cache;
    this.dictionary = dictionary;
  }

  public Tree tree(RecordContext ctx) {
    UiMetadataCache.Menu menu = cache.menu(ctx.tenant());
    Map<UUID, List<RecordData>> modulesByApp = new LinkedHashMap<>();
    for (RecordData m : menu.modules()) {
      if (m.get("application") instanceof UUID app) {
        modulesByApp.computeIfAbsent(app, k -> new ArrayList<>()).add(m);
      }
    }
    List<Application> out = new ArrayList<>();
    for (RecordData app : menu.applications()) {
      if (!Boolean.TRUE.equals(app.get("active"))) {
        continue;
      }
      Set<String> appRoles = roles(app.get("roles"));
      List<Module> modules = new ArrayList<>();
      for (RecordData m : modulesByApp.getOrDefault(app.sysId(), List.of())) {
        if (!Boolean.TRUE.equals(m.get("active")) || !visible(ctx, appRoles, m)) {
          continue;
        }
        Module module = module(ctx, m);
        if (module != null) {
          modules.add(module);
        }
      }
      if (modules.stream().anyMatch(mod -> !"SEPARATOR".equals(mod.linkType()))) {
        out.add(
            new Application(
                app.sysId().toString(), title(ctx, app), nullable(app.get("hint")), modules));
      }
    }
    return new Tree(out);
  }

  /** P-09 §3: override면 모듈 roles만, 아니면 애플리케이션 roles와 (비어 있지 않은) 모듈 roles 모두. admin은 통과 */
  static boolean visible(RecordContext ctx, Set<String> appRoles, RecordData module) {
    if (ctx.system() || ctx.hasRole(ADMIN)) {
      return true;
    }
    Set<String> moduleRoles = roles(module.get("roles"));
    if (Boolean.TRUE.equals(module.get("override_menu_roles"))) {
      return matches(ctx, moduleRoles);
    }
    return matches(ctx, appRoles) && matches(ctx, moduleRoles);
  }

  private static boolean matches(RecordContext ctx, Set<String> required) {
    return required.isEmpty() || required.stream().anyMatch(ctx::hasRole);
  }

  /** 링크 계산 (P-09 §3 link_type 표). 렌더링할 수 없는 모듈은 null */
  private Module module(RecordContext ctx, RecordData m) {
    String linkType = str(m.get("link_type"));
    String table = nullable(m.get("name"));
    String filter = str(m.get("filter"));
    String view = str(m.get("view_name"));
    String url;
    String target = "self";
    switch (linkType) {
      case "LIST", "NEW" -> {
        if (table == null || dictionary.table(ctx.tenant(), table).isEmpty()) {
          return null;
        }
        url =
            "LIST".equals(linkType)
                ? withParams("/app/" + table + "/list", "query", filter, "view", view)
                : withParams("/app/" + table + "/new", "view", view);
      }
      case "HOMEPAGE" -> url = "/app/home";
      case "URL" -> {
        String q = str(m.get("query"));
        if (UserDataWriteHook.isAppPath(q)) {
          url = q;
          target = "_blank".equals(m.get("window_name")) ? "blank" : "self";
        } else if (isHttp(q)) {
          url = q;
          target = "blank";
        } else {
          return null;
        }
      }
      case "SEPARATOR" -> url = null;
      default -> {
        return null;
      }
    }
    return new Module(
        m.sysId().toString(),
        title(ctx, m),
        linkType,
        table,
        filter,
        view,
        url,
        target,
        nullable(m.get("hint")));
  }

  /** 메뉴 제목은 translated_field다 (P-19 §3) */
  private String title(RecordContext ctx, RecordData menu) {
    String title = str(menu.get("title"));
    return dictionary
        .table(ctx.tenant(), menu.table())
        .flatMap(t -> t.field("title").map(f -> translations.value(ctx, t, f, title)))
        .orElse(title);
  }

  static String withParams(String path, String... pairs) {
    List<String> parts = new ArrayList<>();
    for (int i = 0; i + 1 < pairs.length; i += 2) {
      if (pairs[i + 1] != null && !pairs[i + 1].isEmpty()) {
        parts.add(pairs[i] + "=" + URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
      }
    }
    return parts.isEmpty() ? path : path + "?" + String.join("&", parts);
  }

  /** 호스트가 있는 http(s) URI. 모듈 저장 검사({@link UiMetadataWriteHook})도 같은 규칙. */
  static boolean isHttp(String url) {
    try {
      URI uri = new URI(url);
      String scheme = uri.getScheme();
      return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
          && uri.getHost() != null;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  static Set<String> roles(Object raw) {
    if (raw == null) {
      return Set.of();
    }
    return Arrays.stream(raw.toString().split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .collect(Collectors.toUnmodifiableSet());
  }

  private static String str(Object v) {
    return v == null ? "" : v.toString();
  }

  private static String nullable(Object v) {
    return v == null || v.toString().isEmpty() ? null : v.toString();
  }
}

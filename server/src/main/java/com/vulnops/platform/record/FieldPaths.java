package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** reference dot-walk 필드 경로 ({@code assigned_to.name}, 최대 3단계 — P-03 §6과 같은 제한). */
public final class FieldPaths {

  public static final int MAX_HOPS = 3;

  private FieldPaths() {}

  /**
   * 경로의 각 단계 필드 (활성 필드만, 마지막 앞은 reference). 잘못된 경로면 empty.
   *
   * @return 첫 단계부터 마지막 필드까지
   */
  public static Optional<List<FieldMeta>> resolve(
      TableMeta table, String path, Map<String, TableMeta> tables) {
    if (path == null || path.isEmpty()) {
      return Optional.empty();
    }
    String[] parts = path.split("\\.", -1);
    if (parts.length > MAX_HOPS + 1) {
      return Optional.empty();
    }
    List<FieldMeta> chain = new ArrayList<>();
    TableMeta current = table;
    for (int i = 0; i < parts.length; i++) {
      if (current == null) {
        return Optional.empty();
      }
      Optional<FieldMeta> f = current.activeField(parts[i]);
      if (f.isEmpty()) {
        return Optional.empty();
      }
      chain.add(f.get());
      if (i < parts.length - 1) {
        if (!f.get().isReference()) {
          return Optional.empty();
        }
        current = tables.get(f.get().reference());
      }
    }
    return Optional.of(chain);
  }

  public static boolean isDotWalk(String path) {
    return path.indexOf('.') >= 0;
  }
}

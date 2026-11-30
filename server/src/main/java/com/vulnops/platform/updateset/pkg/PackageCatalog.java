package com.vulnops.platform.updateset.pkg;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/** {@code classpath:packages/*.json}을 읽어 의존 순서로 정렬한다. 기동 시 한 번 읽고 검증한다(잘못된 패키지면 기동 실패). */
@Component
public class PackageCatalog {

  static final String LOCATION = "classpath*:packages/*.json";

  private final List<PackageDocument> ordered;

  public PackageCatalog(PackageReader reader) {
    this.ordered = order(load(reader));
  }

  public List<PackageDocument> ordered() {
    return ordered;
  }

  private static List<PackageDocument> load(PackageReader reader) {
    try {
      Resource[] resources = new PathMatchingResourcePatternResolver().getResources(LOCATION);
      List<PackageDocument> docs = new ArrayList<>();
      for (Resource r : resources) {
        docs.add(reader.read(r.getInputStream(), r.getFilename()));
      }
      return docs;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 위상 정렬. 같은 깊이는 이름순(결정적). 누락된 의존성·순환이면 실패. */
  public static List<PackageDocument> order(List<PackageDocument> docs) {
    Map<String, PackageDocument> byName = new LinkedHashMap<>();
    docs.stream()
        .sorted((a, b) -> a.manifest().name().compareTo(b.manifest().name()))
        .forEach(d -> {
          if (byName.put(d.manifest().name(), d) != null) {
            throw new PackageIntegrityException("duplicate package: " + d.manifest().name());
          }
        });
    List<PackageDocument> result = new ArrayList<>();
    Set<String> done = new HashSet<>();
    Set<String> visiting = new HashSet<>();
    for (String name : byName.keySet()) {
      visit(name, byName, done, visiting, result);
    }
    return List.copyOf(result);
  }

  private static void visit(
      String name,
      Map<String, PackageDocument> byName,
      Set<String> done,
      Set<String> visiting,
      List<PackageDocument> result) {
    if (done.contains(name)) {
      return;
    }
    PackageDocument doc = byName.get(name);
    if (doc == null) {
      throw new PackageIntegrityException("missing package dependency: " + name);
    }
    if (!visiting.add(name)) {
      throw new PackageIntegrityException("circular package dependency: " + name);
    }
    for (String dep : doc.manifest().dependsOn()) {
      visit(dep, byName, done, visiting, result);
    }
    visiting.remove(name);
    done.add(name);
    result.add(doc);
  }
}

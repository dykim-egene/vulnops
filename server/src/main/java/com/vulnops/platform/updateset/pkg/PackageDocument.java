package com.vulnops.platform.updateset.pkg;

import java.util.List;

public record PackageDocument(PackageManifest manifest, List<PackageEntry> entries) {

  public PackageDocument {
    entries = entries == null ? List.of() : List.copyOf(entries);
  }
}

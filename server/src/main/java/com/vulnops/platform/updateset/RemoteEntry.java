package com.vulnops.platform.updateset;

import com.vulnops.platform.updateset.pkg.PackageEntry;
import java.util.UUID;

/** Remote Update Set 엔트리 ({@code sys_remote_update_entry} 행) */
record RemoteEntry(UUID id, PackageEntry entry) {}

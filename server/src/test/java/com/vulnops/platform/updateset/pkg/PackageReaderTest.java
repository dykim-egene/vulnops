package com.vulnops.platform.updateset.pkg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PackageReaderTest {

  private final JsonMapper mapper = JsonMapper.builder().build();
  private final PackageReader reader = new PackageReader();

  private ObjectNode pkg(String name, String... deps) {
    ObjectNode root = mapper.createObjectNode();
    ObjectNode m = root.putObject("manifest");
    m.put("name", name).put("scope", "global").put("version", "1.0.0").put("type", "baseline");
    var dependsOn = m.putArray("dependsOn");
    for (String dep : deps) {
      dependsOn.add(dep);
    }
    ObjectNode e = root.putArray("entries").addObject();
    e.put("table", "sys_properties")
        .put("sysId", "01a22bc4-4e1e-7eee-aca6-ee9da8dd19c7")
        .put("action", "INSERT_OR_UPDATE");
    e.putObject("payload").put("name", "x").put("value", "1");
    m.put("checksum", PackageChecksum.compute(root));
    return root;
  }

  @Test
  void acceptsValidChecksum() {
    PackageDocument doc = reader.read(pkg("a"), "a.json");
    assertThat(doc.manifest().name()).isEqualTo("a");
    assertThat(doc.entries()).hasSize(1);
  }

  @Test
  void checksumIgnoresKeyOrderAndFormatting() {
    ObjectNode a = pkg("a");
    String reordered =
        a.toString().replace("\"name\":\"x\",\"value\":\"1\"", "\"value\":\"1\",\"name\":\"x\"");
    assertThat(PackageChecksum.compute(mapper.readTree(reordered)))
        .isEqualTo(a.get("manifest").get("checksum").asString());
  }

  @Test
  void rejectsTamperedPayload() {
    ObjectNode root = pkg("a");
    ((ObjectNode) root.get("entries").get(0).get("payload")).put("value", "2");
    assertThatThrownBy(() -> reader.read(root, "a.json"))
        .isInstanceOf(PackageIntegrityException.class)
        .hasMessageContaining("checksum mismatch");
  }

  @Test
  void ordersByDependencies() {
    List<PackageDocument> docs =
        List.of(
            reader.read(pkg("c", "b"), "c"),
            reader.read(pkg("a"), "a"),
            reader.read(pkg("b", "a"), "b"));
    assertThat(PackageCatalog.order(docs))
        .extracting(d -> d.manifest().name())
        .containsExactly("a", "b", "c");
  }

  @Test
  void rejectsMissingAndCircularDependencies() {
    assertThatThrownBy(() -> PackageCatalog.order(List.of(reader.read(pkg("a", "zzz"), "a"))))
        .hasMessageContaining("missing package dependency");
    assertThatThrownBy(() ->
            PackageCatalog.order(
                List.of(reader.read(pkg("a", "b"), "a"), reader.read(pkg("b", "a"), "b"))))
        .hasMessageContaining("circular");
  }
}

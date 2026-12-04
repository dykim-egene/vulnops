package com.vulnops.platform.rest.explorer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RestExplorerUnitTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void pathMustTargetTableOrScriptedApiWithoutTraversal() {
    assertThat(RestExplorerService.checkPath("/api/v1/table/incident")).isNotNull();
    assertThat(RestExplorerService.checkPath("/api/v1/x/x_vuln/vuln_api/v1/items")).isNotNull();
    for (String bad :
        new String[] {
          null,
          "",
          "/api/v1/auth/me",
          "/api/v1/table/../auth/me",
          "/api/v1/table/%2e%2e/auth",
          "/api/v1/table/a%2Fb",
          "/api/v1/table//x",
          "/api/v1/table/x?y=1",
          "/api/v1/table/x#y",
          "/api/v1/table/x\\y",
          "/api/v1/x/a/b/{id}",
          "http://evil/api/v1/table/x",
          "/api/v1/table/x/.."
        }) {
      assertThatThrownBy(() -> RestExplorerService.checkPath(bad))
          .as(String.valueOf(bad))
          .isInstanceOf(ApiException.class);
    }
  }

  @Test
  void authAndHopByHopHeadersAreRejected() {
    assertThat(RestExplorerService.checkHeader("X-Custom", "1")).contains("X-Custom");
    for (String name :
        new String[] {
          "Authorization",
          "cookie",
          "Host",
          "X-Forwarded-For",
          "Forwarded",
          "Content-Length",
          "bad name"
        }) {
      assertThatThrownBy(() -> RestExplorerService.checkHeader(name, "v"))
          .as(name)
          .isInstanceOf(ApiException.class);
    }
    assertThatThrownBy(() -> RestExplorerService.checkHeader("X-A", "a\r\nInjected: 1"))
        .isInstanceOf(ApiException.class);
  }

  @Test
  void queryIsEncoded() {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("query", "state=1^name=a b&c");
    q.put("limit", "5");
    assertThat(RestExplorerService.queryString(q))
        .isEqualTo("?query=state%3D1%5Ename%3Da+b%26c&limit=5");
    assertThat(RestExplorerService.queryString(Map.of())).isEmpty();
  }

  @Test
  void jsonPathSubset() {
    JsonNode root = JSON.readTree("{\"result\":[{\"sys_id\":\"a\",\"n\":null}],\"x-y\":1}");
    assertThat(JsonPathLite.read(root, "$.result[0].sys_id"))
        .get()
        .extracting(JsonNode::asString)
        .isEqualTo("a");
    assertThat(JsonPathLite.read(root, "$.result[0].n")).get().matches(JsonNode::isNull);
    assertThat(JsonPathLite.read(root, "$.result[1]")).isEmpty();
    assertThat(JsonPathLite.read(root, "$.result.sys_id")).isEmpty();
    assertThat(JsonPathLite.read(root, "$.x-y")).isPresent();
    assertThat(JsonPathLite.read(root, "$")).isPresent();
    assertThat(JsonPathLite.validate("$..sys_id")).isPresent();
    assertThat(JsonPathLite.validate("$.result[*]")).isPresent();
    assertThat(JsonPathLite.validate("result")).isPresent();
  }

  @Test
  void variablesAreSubstitutedAndUnknownOnesFail() {
    assertThat(RestTestRunner.substitute("/api/v1/table/t/${id}", Map.of("id", "$1\\x")))
        .isEqualTo("/api/v1/table/t/$1\\x");
    assertThat(RestTestRunner.substitute(null, Map.of())).isNull();
    assertThatThrownBy(() -> RestTestRunner.substitute("${missing}", Map.of()))
        .isInstanceOf(ApiException.class);
  }

  @Test
  void valueComparisonIsStringBased() {
    assertThat(RestTestRunner.same(JSON.readTree("5"), JSON.readTree("\"5\""))).isTrue();
    assertThat(RestTestRunner.same(JSON.readTree("true"), JSON.readTree("\"true\""))).isTrue();
    assertThat(RestTestRunner.same(JSON.readTree("null"), null)).isTrue();
    assertThat(RestTestRunner.same(JSON.readTree("[1]"), JSON.readTree("[1]"))).isTrue();
    assertThat(RestTestRunner.same(JSON.readTree("\"a\""), JSON.readTree("\"b\""))).isFalse();
  }
}

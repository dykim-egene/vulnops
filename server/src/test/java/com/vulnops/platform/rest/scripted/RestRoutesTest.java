package com.vulnops.platform.rest.scripted;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RestRoutesTest {

  private static RestRoutes.Operation op(String method, String path, String version) {
    return new RestRoutes.Operation(
        UUID.randomUUID(),
        0,
        method + " " + path,
        method,
        version,
        path,
        RestRoutes.parsePath(path).orElseThrow(),
        "",
        Set.of());
  }

  @Test
  void parsesPathTemplates() {
    assertThat(RestRoutes.parsePath("/")).contains(List.of());
    assertThat(RestRoutes.parsePath("/items/{id}/transition"))
        .contains(List.of("items", "{id}", "transition"));
    assertThat(RestRoutes.parsePath("items")).isEmpty();
    assertThat(RestRoutes.parsePath("/a//b")).isEmpty();
    assertThat(RestRoutes.parsePath("/a/{id}/{id}")).isEmpty();
    assertThat(RestRoutes.parsePath("/a/{1x}")).isEmpty();
    assertThat(RestRoutes.parsePath("/a/b c")).isEmpty();
  }

  @Test
  void literalSegmentsWinOverParameters() {
    RestRoutes.Operation param = op("GET", "/items/{id}", "v1");
    RestRoutes.Operation literal = op("GET", "/items/special", "v1");
    List<RestRoutes.Operation> ops = List.of(param, literal);

    var special = RestRoutes.match(ops, "v1", "GET", List.of("items", "special"));
    assertThat(special).isEqualTo(new RestRoutes.Found(literal, Map.of()));
    var other = RestRoutes.match(ops, "v1", "GET", List.of("items", "abc"));
    assertThat(other).isEqualTo(new RestRoutes.Found(param, Map.of("id", "abc")));
  }

  @Test
  void earlierLiteralWinsWhenCountsTie() {
    RestRoutes.Operation a = op("GET", "/{x}/b", "v1");
    RestRoutes.Operation b = op("GET", "/a/{y}", "v1");
    var m = RestRoutes.match(List.of(a, b), "v1", "GET", List.of("a", "b"));
    assertThat(m).isEqualTo(new RestRoutes.Found(b, Map.of("y", "b")));
  }

  @Test
  void methodMismatchIs405AndVersionsAreSeparate() {
    RestRoutes.Operation get = op("GET", "/items/{id}", "v1");
    RestRoutes.Operation put = op("PUT", "/items/{id}", "v1");
    RestRoutes.Operation v2 = op("GET", "/items/{id}", "v2");
    List<RestRoutes.Operation> ops = List.of(get, put, v2);

    assertThat(RestRoutes.match(ops, "v1", "DELETE", List.of("items", "1")))
        .isEqualTo(new RestRoutes.MethodNotAllowed(Set.of("GET", "PUT")));
    assertThat(RestRoutes.match(ops, "v2", "GET", List.of("items", "1")))
        .isEqualTo(new RestRoutes.Found(v2, Map.of("id", "1")));
    assertThat(RestRoutes.match(ops, "v3", "GET", List.of("items", "1")))
        .isInstanceOf(RestRoutes.NotFound.class);
    assertThat(RestRoutes.match(ops, "v1", "GET", List.of("items")))
        .isInstanceOf(RestRoutes.NotFound.class);
  }

  @Test
  void lessSpecificPathServesOtherMethods() {
    RestRoutes.Operation getById = op("GET", "/a/{id}", "v1");
    RestRoutes.Operation postB = op("POST", "/a/b", "v1");
    assertThat(RestRoutes.match(List.of(getById, postB), "v1", "GET", List.of("a", "b")))
        .isEqualTo(new RestRoutes.Found(getById, Map.of("id", "b")));
  }
}

import { describe, expect, it } from "vitest";
import { snippet, TOKEN_PLACEHOLDER, url, type SnippetInput } from "./snippets";

const base: SnippetInput = {
  origin: "https://vulnops.example",
  method: "POST",
  path: "/api/v1/table/x_vuln_item",
  query: { query: "state=1^name=a b" },
  headers: { "X-Trace": "it's" },
  body: '{"name":"O\'Neil"}',
};

describe("코드 스니펫", () => {
  it("쿼리를 인코딩하고 토큰은 자리표시자만 넣는다", () => {
    expect(url(base)).toBe(
      "https://vulnops.example/api/v1/table/x_vuln_item?query=state%3D1%5Ename%3Da+b",
    );
    for (const lang of ["curl", "javascript", "java", "python"] as const) {
      const s = snippet(lang, base);
      expect(s).toContain(`Bearer ${TOKEN_PLACEHOLDER}`);
      expect(s).toContain("POST");
      expect(s).toContain("Content-Type");
    }
  });

  it("cURL은 작은따옴표를 셸 안전하게 이스케이프한다", () => {
    const s = snippet("curl", base);
    expect(s).toContain(`-H 'X-Trace: it'\\''s'`);
    expect(s).toContain(`--data-raw '{"name":"O'\\''Neil"}'`);
  });

  it("본문 없는 GET은 Content-Type과 본문을 넣지 않는다", () => {
    const s = snippet("python", {
      ...base,
      method: "GET",
      body: null,
      headers: {},
    });
    expect(s).not.toContain("Content-Type");
    expect(s).not.toContain("data=");
    expect(snippet("java", { ...base, method: "GET", body: null })).toContain(
      "noBody()",
    );
  });
});

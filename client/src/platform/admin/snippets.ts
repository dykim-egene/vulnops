import type { HttpMethod } from "../../api/restExplorer";

/** Explorer 코드 스니펫 (P-10 §4.5). 토큰은 자리표시자로만 넣는다. */

export interface SnippetInput {
  origin: string;
  method: HttpMethod;
  path: string;
  query: Record<string, string>;
  headers: Record<string, string>;
  body: string | null;
}

export type SnippetLanguage = "curl" | "javascript" | "java" | "python";
export const SNIPPET_LANGUAGES: readonly SnippetLanguage[] = [
  "curl",
  "javascript",
  "java",
  "python",
];
export const TOKEN_PLACEHOLDER = "<ACCESS_TOKEN>";

export function url(input: SnippetInput): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(input.query)) if (k) q.set(k, v);
  const s = q.toString();
  return `${input.origin}${input.path}${s ? `?${s}` : ""}`;
}

function allHeaders(input: SnippetInput): [string, string][] {
  const h: [string, string][] = [
    ["Authorization", `Bearer ${TOKEN_PLACEHOLDER}`],
    ["Accept", "application/json"],
  ];
  if (
    input.body &&
    !Object.keys(input.headers).some((k) => k.toLowerCase() === "content-type")
  ) {
    h.push(["Content-Type", "application/json"]);
  }
  for (const [k, v] of Object.entries(input.headers)) if (k) h.push([k, v]);
  return h;
}

const shellQuote = (s: string) => `'${s.replace(/'/g, `'\\''`)}'`;
const jsString = (s: string) => JSON.stringify(s);

export function snippet(lang: SnippetLanguage, input: SnippetInput): string {
  const u = url(input);
  const headers = allHeaders(input);
  switch (lang) {
    case "curl":
      return [
        `curl -X ${input.method} ${shellQuote(u)}`,
        ...headers.map(([k, v]) => `  -H ${shellQuote(`${k}: ${v}`)}`),
        ...(input.body ? [`  --data-raw ${shellQuote(input.body)}`] : []),
      ].join(" \\\n");
    case "javascript":
      return [
        `const res = await fetch(${jsString(u)}, {`,
        `  method: ${jsString(input.method)},`,
        `  headers: {`,
        ...headers.map(([k, v]) => `    ${jsString(k)}: ${jsString(v)},`),
        `  },`,
        ...(input.body ? [`  body: ${jsString(input.body)},`] : []),
        `});`,
        `console.log(res.status, await res.json());`,
      ].join("\n");
    case "java":
      return [
        `HttpRequest request = HttpRequest.newBuilder(URI.create(${jsString(u)}))`,
        ...headers.map(
          ([k, v]) => `    .header(${jsString(k)}, ${jsString(v)})`,
        ),
        `    .method(${jsString(input.method)}, ${
          input.body
            ? `HttpRequest.BodyPublishers.ofString(${jsString(input.body)})`
            : "HttpRequest.BodyPublishers.noBody()"
        })`,
        `    .build();`,
        `HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());`,
        `System.out.println(response.statusCode() + " " + response.body());`,
      ].join("\n");
    case "python":
      return [
        `import requests`,
        ``,
        `response = requests.request(`,
        `    ${jsString(input.method)},`,
        `    ${jsString(u)},`,
        `    headers={`,
        ...headers.map(([k, v]) => `        ${jsString(k)}: ${jsString(v)},`),
        `    },`,
        ...(input.body
          ? [`    data=${jsString(input.body)}.encode("utf-8"),`]
          : []),
        `    timeout=30,`,
        `)`,
        `print(response.status_code, response.json())`,
      ].join("\n");
  }
}

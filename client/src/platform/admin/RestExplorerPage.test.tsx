import { fireEvent, screen, waitFor } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import {
  afterAll,
  afterEach,
  beforeAll,
  describe,
  expect,
  it,
  vi,
} from "vitest";
import { server } from "../../test/msw";
import { renderWithShell } from "../../test/renderWithShell";
import { RestExplorerPage } from "./RestExplorerPage";

vi.mock("../script/monaco/loadMonaco", () => ({
  loadMonaco: () => Promise.reject(new Error("no monaco in jsdom")),
}));

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const EDITOR_LOADING = "편집기를 불러오는 중…";
const COLLECTION = "0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a71";

function render() {
  renderWithShell("/app/rest-explorer", [
    { path: "/app/rest-explorer", element: <RestExplorerPage /> },
  ]);
}

/** Monaco 로드 실패 후 남는 textarea (로드 전 textarea는 교체되므로 기다린다) */
async function bodyEditor() {
  await waitFor(() =>
    expect(screen.queryByText(EDITOR_LOADING)).not.toBeInTheDocument(),
  );
  return screen.getByRole("textbox", { name: "본문 (JSON)" });
}

function captureExecute() {
  const sent: unknown[] = [];
  server.use(
    http.post("/api/v1/rest-explorer/execute", async ({ request }) => {
      sent.push(await request.json());
      return HttpResponse.json({
        result: {
          status: 200,
          headers: { "x-total-count": "1" },
          body: '{"result":[{"number":"VUL0001"}]}',
          truncated: false,
          durationMs: 12,
          runAs: "admin",
        },
      });
    }),
  );
  return sent;
}

describe("REST API Explorer", () => {
  it("Table API 요청을 서버 실행기로 보내고 응답을 포맷해 보여 준다", async () => {
    const sent = captureExecute();
    render();
    fireEvent.change(await screen.findByLabelText("테이블"), {
      target: { value: "x_vuln_item" },
    });
    fireEvent.change(screen.getByLabelText("Encoded Query"), {
      target: { value: "state=1" },
    });
    fireEvent.click(screen.getByRole("button", { name: "보내기" }));

    expect(
      await screen.findByText("상태 200 · 12ms · 실행 주체 admin"),
    ).toBeInTheDocument();
    expect(screen.getByTestId("explorer-body").textContent).toContain(
      '"number": "VUL0001"',
    );
    expect(sent).toEqual([
      {
        method: "GET",
        path: "/api/v1/table/x_vuln_item",
        query: { query: "state=1", limit: "10" },
        headers: {},
        body: null,
        runAs: "",
      },
    ]);
    expect(screen.getByTestId("explorer-snippet").textContent).toContain(
      "<ACCESS_TOKEN>",
    );
  });

  it("쓰기 메서드는 확인을 받은 뒤에만 실행한다", async () => {
    const sent = captureExecute();
    const confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
    render();
    fireEvent.change(await screen.findByLabelText("테이블"), {
      target: { value: "x_vuln_item" },
    });
    fireEvent.change(screen.getByLabelText("메서드"), {
      target: { value: "POST" },
    });
    fireEvent.change(await bodyEditor(), {
      target: { value: '{"name":"a"}' },
    });
    fireEvent.click(screen.getByRole("button", { name: "보내기" }));
    expect(confirm).toHaveBeenCalledWith(
      "POST 요청은 데이터를 바꿉니다. 실행할까요?",
    );
    expect(sent).toHaveLength(0);

    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole("button", { name: "보내기" }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({
      method: "POST",
      body: '{"name":"a"}',
      query: {},
    });
  });

  it("올바르지 않은 JSON 본문은 보낼 수 없다", async () => {
    render();
    fireEvent.change(await screen.findByLabelText("테이블"), {
      target: { value: "x_vuln_item" },
    });
    fireEvent.change(screen.getByLabelText("메서드"), {
      target: { value: "PATCH" },
    });
    fireEvent.change(await bodyEditor(), {
      target: { value: "{bad" },
    });
    expect(
      screen.getByText("본문이 올바른 JSON이 아닙니다."),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "보내기" })).toBeDisabled();
  });

  it("요청을 테스트 케이스로 저장한다", async () => {
    let saved: unknown = null;
    server.use(
      http.get("/api/v1/table/sys_rest_test_collection", () =>
        HttpResponse.json(
          { result: [{ sys_id: COLLECTION, name: "Smoke" }] },
          { headers: { "X-Total-Count": "1" } },
        ),
      ),
      http.post("/api/v1/table/sys_rest_test", async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json(
          { result: { sys_id: COLLECTION } },
          { status: 201 },
        );
      }),
    );
    captureExecute();
    render();
    fireEvent.change(await screen.findByLabelText("테이블"), {
      target: { value: "x_vuln_item" },
    });
    fireEvent.click(screen.getByRole("button", { name: "보내기" }));
    await screen.findByText("상태 200 · 12ms · 실행 주체 admin");

    await screen.findByRole("option", { name: "Smoke" });
    fireEvent.change(screen.getByLabelText("컬렉션"), {
      target: { value: COLLECTION },
    });
    fireEvent.change(screen.getByLabelText("테스트 이름"), {
      target: { value: "list items" },
    });
    fireEvent.click(screen.getByRole("button", { name: "저장" }));
    expect(
      await screen.findByText("테스트 케이스를 저장했습니다."),
    ).toBeInTheDocument();
    expect(saved).toEqual({
      collection: COLLECTION,
      name: "list items",
      http_method: "GET",
      path: "/api/v1/table/x_vuln_item",
      query: '{"limit":"10"}',
      headers: null,
      body: null,
      expected_status: 200,
    });
  });

  it("역할이 없으면 화면을 쓸 수 없다", async () => {
    server.use(
      http.get("/api/v1/auth/me", () =>
        HttpResponse.json({
          result: {
            user: { sys_id: "u", user_name: "u", name: "u" },
            tenant: "demo",
            roles: [],
          },
        }),
      ),
    );
    render();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "rest_api_explorer 역할이 필요합니다.",
    );
  });
});

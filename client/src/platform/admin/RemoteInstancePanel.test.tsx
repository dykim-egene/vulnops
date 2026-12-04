import { fireEvent, screen } from "@testing-library/react";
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
import { formExtensions } from "./formExtensions";
import { RemoteInstancePanel } from "./RemoteInstancePanel";

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const INSTANCE = "0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a61";
const SET = "0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a62";
const REMOTE = "0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a63";

function render(onChanged = vi.fn()) {
  renderWithShell("/x", [
    {
      path: "/x",
      element: (
        <RemoteInstancePanel
          table="sys_remote_instance"
          sysId={INSTANCE}
          record={{}}
          onChanged={onChanged}
        />
      ),
    },
    { path: "/app/:table/:sysId", element: <p>remote form</p> },
  ]);
  return onChanged;
}

describe("원격 인스턴스 패널", () => {
  it("sys_remote_instance 폼에 등록된다", () => {
    expect(formExtensions("sys_remote_instance")).toHaveLength(1);
  });

  it("연결 테스트 결과와 서버 오류 메시지를 보여 준다", async () => {
    server.use(
      http.post(`/api/v1/updateset/remote-instances/${INSTANCE}/test`, () =>
        HttpResponse.json({ result: { ok: true, sets: 3 } }),
      ),
    );
    render();
    fireEvent.click(screen.getByRole("button", { name: "연결 테스트" }));
    expect(
      await screen.findByText("연결되었습니다. 원격의 완료된 Update Set 3개"),
    ).toBeInTheDocument();

    server.use(
      http.post(`/api/v1/updateset/remote-instances/${INSTANCE}/test`, () =>
        HttpResponse.json(
          {
            status: 400,
            code: "REMOTE_BLOCKED_HOST",
            detail: "허용 호스트 목록에 없는 호스트입니다",
          },
          {
            status: 400,
            headers: { "Content-Type": "application/problem+json" },
          },
        ),
      ),
    );
    fireEvent.click(screen.getByRole("button", { name: "연결 테스트" }));
    expect(await screen.findByRole("alert")).toBeInTheDocument();
  });

  it("원격 세트를 불러와 가져오면 가져온 Update Set으로 이동한다", async () => {
    let retrieved: unknown = null;
    server.use(
      http.get(`/api/v1/updateset/remote-instances/${INSTANCE}/sets`, () =>
        HttpResponse.json({
          result: [
            {
              sys_id: SET,
              name: "Release 1",
              scope: "global",
              description: null,
              completed_on: "2026-12-04T00:00:00Z",
              entries: 4,
            },
          ],
        }),
      ),
      http.post(
        `/api/v1/updateset/remote-instances/${INSTANCE}/retrieve`,
        async ({ request }) => {
          retrieved = await request.json();
          return HttpResponse.json(
            {
              result: {
                sysId: REMOTE,
                name: "Release 1",
                state: "loaded",
                problems: [],
              },
            },
            { status: 201 },
          );
        },
      ),
    );
    const onChanged = render();
    fireEvent.click(
      screen.getByRole("button", { name: "원격 Update Set 불러오기" }),
    );
    expect(await screen.findByText("Release 1")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "가져오기" }));
    expect(await screen.findByText("remote form")).toBeInTheDocument();
    expect(retrieved).toEqual({ setId: SET });
    expect(onChanged).toHaveBeenCalled();
  });
});

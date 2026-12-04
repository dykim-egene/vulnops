import { fireEvent, screen } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { afterAll, afterEach, beforeAll, describe, expect, it } from "vitest";
import { server } from "../../test/msw";
import { renderWithShell } from "../../test/renderWithShell";
import { formExtensions } from "./formExtensions";
import { RestTestCollectionPanel } from "./RestTestCollectionPanel";

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const COLLECTION = "0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a81";

describe("REST 테스트 컬렉션 패널", () => {
  it("sys_rest_test_collection 폼에 등록된다", () => {
    expect(formExtensions("sys_rest_test_collection")).toHaveLength(1);
  });

  it("컬렉션을 실행하고 결과를 보여 준다", async () => {
    let body: unknown = null;
    server.use(
      http.post(
        `/api/v1/rest-explorer/collections/${COLLECTION}/run`,
        async ({ request }) => {
          body = await request.json();
          return HttpResponse.json({
            result: {
              runId: "r1",
              runAs: "admin",
              passed: 1,
              failed: 1,
              results: [
                {
                  test: "t1",
                  name: "create",
                  status: 201,
                  passed: true,
                  durationMs: 5,
                  message: null,
                },
                {
                  test: "t2",
                  name: "read",
                  status: 404,
                  passed: false,
                  durationMs: 3,
                  message: "status 404 (기대 200)",
                },
              ],
            },
          });
        },
      ),
    );
    renderWithShell("/x", [
      {
        path: "/x",
        element: (
          <RestTestCollectionPanel
            table="sys_rest_test_collection"
            sysId={COLLECTION}
            record={{}}
            onChanged={() => {}}
          />
        ),
      },
    ]);
    fireEvent.click(screen.getByRole("button", { name: "컬렉션 실행" }));
    expect(await screen.findByText("통과 1 · 실패 1")).toBeInTheDocument();
    expect(screen.getByText("status 404 (기대 200)")).toBeInTheDocument();
    expect(body).toEqual({ runAs: "" });
  });
});

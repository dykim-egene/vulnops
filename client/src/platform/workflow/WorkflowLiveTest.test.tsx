import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { RunDetail, WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { LiveTestDialog } from './LiveTestDialog';
import { RunDetailPage } from './RunDetailPage';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const WF = '55555555-5555-4555-8555-555555555555';
const RUN = '66666666-6666-4666-8666-666666666666';

const definition: WorkflowDefinition = {
  trigger: { type: 'record_created', table: 'incident' },
  stages: [{ id: 'main', steps: [{ id: 'set', type: 'action', action: 'update_record', inputs: { values: { state: '2' } } }] }],
};

describe('실제 실행 시험 시작', () => {
  it('초안을 저장한 뒤 대상 레코드로 시작하고 실행 상세로 이동한다', async () => {
    let body: unknown = null;
    const beforeStart = vi.fn(() => Promise.resolve());
    server.use(
      http.post(`/api/v1/workflow/${WF}/live-test`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ result: { run: RUN } });
      }),
    );
    renderWithShell('/app/x', [
      { path: '/app/x', element: <LiveTestDialog workflowId={WF} definition={definition} beforeStart={beforeStart} onClose={() => undefined} /> },
      { path: '/app/workflow-run/:id', element: <p>run page</p> },
    ]);
    expect(await screen.findByRole('note')).toHaveTextContent(t('workflow.liveTest.warning'));
    const start = screen.getByRole('button', { name: t('workflow.liveTest.start') });
    // 테이블 트리거는 대상 레코드가 있어야 시작한다
    expect(start).toBeDisabled();
    fireEvent.change(screen.getByLabelText(t('workflow.liveTest.record', { table: 'incident' })), { target: { value: 'doc-1' } });
    fireEvent.change(screen.getByLabelText(t('workflow.sim.inputs')), { target: { value: '[1]' } });
    expect(start).toBeDisabled();
    fireEvent.change(screen.getByLabelText(t('workflow.sim.inputs')), { target: { value: '{"reason": "check"}' } });
    fireEvent.click(start);
    expect(await screen.findByText('run page')).toBeInTheDocument();
    expect(beforeStart).toHaveBeenCalledOnce();
    expect(body).toEqual({ sys_id: 'doc-1', inputs: { reason: 'check' } });
  });

  it('꺼져 있으면 서버 오류를 보여 준다', async () => {
    server.use(
      http.post(`/api/v1/workflow/${WF}/live-test`, () =>
        HttpResponse.json({ code: 'WORKFLOW_LIVE_TEST_DISABLED', detail: 'Live tests are turned off' }, { status: 409 }),
      ),
    );
    renderWithShell('/app/x', [
      {
        path: '/app/x',
        element: (
          <LiveTestDialog
            workflowId={WF}
            definition={{ ...definition, trigger: { type: 'manual' } }}
            beforeStart={() => Promise.resolve()}
            onClose={() => undefined}
          />
        ),
      },
    ]);
    fireEvent.click(await screen.findByRole('button', { name: t('workflow.liveTest.start') }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Live tests are turned off');
  });
});

describe('실행 상세의 실제 실행 시험 표시', () => {
  it('시험한 사람과 초안 표시를 보여 준다', async () => {
    const run: RunDetail = {
      sys_id: RUN,
      workflow: WF,
      workflow_name: 'Assign incidents',
      live_test_by: 'tester',
      status: 'completed',
      started_on: '2026-12-15T01:00:00Z',
      definition,
      steps: [],
      truncated: false,
      children: [],
      operations: { retry: false, skip: false, cancel: false },
    };
    server.use(http.get(`/api/v1/workflow/run/${RUN}`, () => HttpResponse.json({ result: run })));
    renderWithShell(`/app/workflow-run/${RUN}`, [{ path: '/app/workflow-run/:id', element: <RunDetailPage /> }]);
    await waitFor(() => expect(screen.getByText(t('workflow.liveTest.by', { name: 'tester' }))).toBeInTheDocument());
    expect(screen.getByText(/Assign incidents/).closest('dd')).toHaveTextContent(t('workflow.liveTest.draft'));
  });
});

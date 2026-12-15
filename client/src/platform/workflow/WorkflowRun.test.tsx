import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import type { RunDetail } from '../../api/workflow';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { RunDetailPage } from './RunDetailPage';
import { RunListPage, runQuery } from './RunListPage';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const RUN = '77777777-7777-4777-8777-777777777777';
const WF = '44444444-4444-4444-8444-444444444444';
const UTC = { ...DEFAULT_DATE_SETTINGS, timeZone: 'UTC' };

const detail = (over: Partial<RunDetail> = {}): RunDetail => ({
  sys_id: RUN,
  workflow: WF,
  workflow_name: 'Assign incidents',
  version: 2,
  table_name: 'incident',
  document: 'doc-1',
  status: 'error',
  stage: 'triage',
  error: 'not ready',
  trigger_type: 'record_created',
  started_by: 'admin',
  run_as: 'admin',
  started_on: '2026-12-14T01:00:00Z',
  ended_on: '2026-12-14T01:00:02Z',
  definition: {
    trigger: { type: 'record_created', table: 'incident' },
    stages: [
      {
        id: 'triage',
        steps: [
          { id: 'first', type: 'action', action: 'log', inputs: { message: 'hi' } },
          { id: 'check', type: 'action', action: 'script', inputs: { script: 'x' } },
        ],
      },
    ],
  },
  steps: [
    {
      sys_id: 's1',
      step_id: 'first',
      step_type: 'action',
      action: 'log',
      status: 'completed',
      run_user: 'admin',
      outputs: { n: 1 },
      started_on: '2026-12-14T01:00:00Z',
      ended_on: '2026-12-14T01:00:01Z',
    },
    {
      sys_id: 's2',
      step_id: 'check',
      step_type: 'action',
      action: 'script',
      status: 'error',
      error: 'not ready',
      started_on: '2026-12-14T01:00:01Z',
    },
  ],
  truncated: false,
  children: [],
  operations: { retry: true, skip: true, skip_step: 'check', cancel: true },
  ...over,
});

describe('실행 검색 조건', () => {
  it('URL 조건을 Encoded Query로 바꾼다', () => {
    const q = runQuery(new URLSearchParams('workflow=w1&status=running,waiting&stage=a^b&from=2026-12-01&to=2026-12-02'), UTC);
    expect(q).toBe(
      'workflow=w1^statusINrunning,waiting^stage=a^^b^started_on>=2026-12-01T00:00:00Z^started_on<=2026-12-02T23:59:59Z^parent_runISEMPTY^ORDERBYDESCstarted_on',
    );
    expect(runQuery(new URLSearchParams('children=1'), UTC)).toBe('ORDERBYDESCstarted_on');
    expect(runQuery(new URLSearchParams('from=yesterday'), UTC)).toBeNull();
  });
});

describe('실행 목록', () => {
  it('URL의 조건으로 검색하고 상세로 연결한다', async () => {
    let query: string | null = null;
    server.use(
      http.get('/api/v1/workflow', () => HttpResponse.json({ result: { workflows: [] } })),
      http.get('/api/v1/table/sys_workflow_run', ({ request }) => {
        query = new URL(request.url).searchParams.get('query');
        return HttpResponse.json({
          result: [
            {
              sys_id: { value: RUN, display_value: RUN },
              workflow: { value: WF, display_value: 'Assign incidents' },
              status: { value: 'error', display_value: 'Error' },
              stage: { value: 'triage', display_value: 'triage' },
              table_name: { value: 'incident', display_value: 'incident' },
              document: { value: 'doc-1', display_value: 'doc-1' },
              started_on: { value: '2026-12-14T01:00:00Z', display_value: '' },
              ended_on: { value: null, display_value: '' },
              error: { value: 'not ready', display_value: 'not ready' },
            },
          ],
          total: 1,
        });
      }),
    );
    renderWithShell(`/app/workflow-runs?workflow=${WF}&status=error`, [{ path: '/app/workflow-runs', element: <RunListPage /> }]);
    const cell = await screen.findByText('Assign incidents');
    const row = cell.closest('tr') as HTMLElement;
    expect(within(row).getByText(t('workflow.run.error'))).toBeInTheDocument();
    expect(within(row).getByRole('link', { name: 'incident' })).toHaveAttribute('href', '/app/incident/doc-1');
    expect(within(row).getAllByRole('link')[0]).toHaveAttribute('href', `/app/workflow-run/${RUN}`);
    expect(query).toContain(`workflow=${WF}^status=error^parent_runISEMPTY`);
  });
});

describe('실행 상세', () => {
  const open = () => renderWithShell(`/app/workflow-run/${RUN}`, [{ path: '/app/workflow-run/:id', element: <RunDetailPage /> }]);

  it('요약과 스텝 기록을 보여 주고 이유를 넣어 재시도한다', async () => {
    let sent: unknown = null;
    server.use(
      http.get(`/api/v1/workflow/run/${RUN}`, () => HttpResponse.json({ result: detail() })),
      http.post(`/api/v1/workflow/run/${RUN}/retry`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({
          result: detail({ status: 'running', error: undefined, operations: { retry: false, skip: false, cancel: true } }),
        });
      }),
    );
    open();
    expect(await screen.findByLabelText(t('workflow.runDetail.summary'))).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Assign incidents' })).toHaveAttribute('href', `/app/workflow-designer/${WF}`);
    expect(screen.getByRole('link', { name: /incident · doc-1/ })).toHaveAttribute('href', '/app/incident/doc-1');
    const errorRow = screen.getByText('check').closest('tr') as HTMLElement;
    expect(within(errorRow).getByText(t('workflow.run.error'))).toBeInTheDocument();
    expect(screen.getByRole('button', { name: t('workflow.runDetail.skipStep', { step: 'check' }) })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: t('workflow.runDetail.retry') }));
    const form = screen.getByRole('form', { name: t('workflow.runDetail.retry') });
    const submit = within(form).getByRole('button', { name: t('workflow.runDetail.retry') });
    expect(submit).toBeDisabled();
    fireEvent.change(within(form).getByLabelText(t('workflow.runDetail.reason')), { target: { value: 'fixed data' } });
    fireEvent.click(submit);
    await waitFor(() => expect(sent).toEqual({ reason: 'fixed data' }));
    expect(await screen.findByText(t('workflow.run.running'))).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: t('workflow.runDetail.retry') })).not.toBeInTheDocument();
  });

  it('조작이 거부되면 서버 메시지를 보여 준다', async () => {
    server.use(
      http.get(`/api/v1/workflow/run/${RUN}`, () => HttpResponse.json({ result: detail() })),
      http.post(`/api/v1/workflow/run/${RUN}/cancel`, () =>
        HttpResponse.json({ status: 409, code: 'WORKFLOW_RUN_STATE', detail: 'Already finished' }, { status: 409 }),
      ),
    );
    open();
    fireEvent.click(await screen.findByRole('button', { name: t('workflow.runDetail.cancel') }));
    const form = screen.getByRole('form', { name: t('workflow.runDetail.cancel') });
    fireEvent.change(within(form).getByLabelText(t('workflow.runDetail.reason')), { target: { value: 'dup' } });
    fireEvent.click(within(form).getByRole('button', { name: t('workflow.runDetail.cancel') }));
    expect(await within(form).findByRole('alert')).toHaveTextContent('Already finished');
  });

  it('조작 권한이 없으면 버튼이 없다', async () => {
    server.use(
      http.get(`/api/v1/workflow/run/${RUN}`, () =>
        HttpResponse.json({ result: detail({ status: 'completed', operations: { retry: false, skip: false, cancel: false } }) }),
      ),
    );
    open();
    await screen.findByLabelText(t('workflow.runDetail.summary'));
    expect(screen.queryByRole('button', { name: t('workflow.runDetail.retry') })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: t('workflow.runDetail.cancel') })).not.toBeInTheDocument();
  });
});

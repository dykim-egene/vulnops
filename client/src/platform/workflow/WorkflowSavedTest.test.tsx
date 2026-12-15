import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { expectedFrom, type SimulationResult, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { SimulateDialog } from './SimulateDialog';
import { TestPanel } from './TestPanel';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const WF = '44444444-4444-4444-8444-444444444444';

const definition: WorkflowDefinition = {
  trigger: { type: 'record_created', table: 'incident' },
  stages: [{ id: 'main', steps: [{ id: 'set', type: 'action', action: 'update_record', inputs: { values: { state: '2' } } }] }],
};

const result: SimulationResult = {
  started: true,
  status: 'completed',
  timed_out: false,
  steps: [
    { step_id: 'main', step_type: 'stage', action: null, status: 'completed', inputs: null, outputs: null, error: null },
    { step_id: 'set', step_type: 'action', action: 'update_record', status: 'completed', inputs: null, outputs: null, error: null },
  ],
  changes: [
    { table: 'incident', sys_id: 'new-1', operation: 'insert', fields: { state: 2, short_description: 'Disk' } },
    { table: 'sys_user', sys_id: 'u1', operation: 'update', fields: { name: 'x' } },
  ],
};

describe('기대 결과 만들기', () => {
  it('끝 상태·단계·스텝·대상 레코드에서 바뀐 필드를 채운다', () => {
    expect(expectedFrom(definition, { values: { short_description: 'Disk' } }, result)).toEqual({
      status: 'completed',
      stages: ['main'],
      steps: ['set'],
      values: { state: '2', short_description: 'Disk' },
    });
    // 기존 레코드면 그 레코드의 변경만
    expect(expectedFrom(definition, { sys_id: 'other' }, result).values).toEqual({});
    expect(expectedFrom(definition, {}, { ...result, started: false }).status).toBe('not_started');
  });
});

describe('모의 실행 결과를 시험으로 저장', () => {
  it('조건과 기대 결과를 시험 레코드로 저장한다', async () => {
    let saved: Record<string, unknown> | null = null;
    server.use(
      http.post(`/api/v1/workflow/${WF}/simulate`, () => HttpResponse.json({ result })),
      http.post('/api/v1/table/sys_workflow_test', async ({ request }) => {
        saved = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ result: { sys_id: 't1' } }, { status: 201 });
      }),
    );
    renderWithShell('/app/x', [
      { path: '/app/x', element: <SimulateDialog workflowId={WF} definition={definition} onResult={() => undefined} onClose={() => undefined} /> },
    ]);
    fireEvent.change(await screen.findByLabelText(t('workflow.sim.newValues')), { target: { value: '{"short_description": "Disk"}' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.sim.run') }));
    const form = await screen.findByRole('form', { name: t('workflow.tests.saveAs') });
    fireEvent.change(within(form).getByLabelText(t('workflow.tests.name')), { target: { value: 'new incident' } });
    fireEvent.click(within(form).getByRole('button', { name: t('workflow.tests.saveAs') }));
    expect(await within(form).findByRole('status')).toHaveTextContent(t('workflow.tests.saved'));
    expect(saved).toMatchObject({
      workflow: WF,
      name: 'new incident',
      request: { values: { short_description: 'Disk' } },
      expected: { status: 'completed', stages: ['main'], steps: ['set'], values: { state: '2' } },
    });
  });
});

describe('저장한 시험 패널', () => {
  const row = (over: Record<string, unknown> = {}) => ({
    sys_id: 't1',
    name: 'new incident',
    active: true,
    request: '{"values": {}}',
    expected: '{"status": "completed"}',
    last_result: 'passed',
    last_message: null,
    last_run_on: '2026-12-14T01:00:00Z',
    ...over,
  });

  it('모두 실행하고 다른 항목을 보여 주며 사용 여부를 바꾼다', async () => {
    let runBody: unknown = null;
    let patched: unknown = null;
    server.use(
      http.get('/api/v1/table/sys_workflow_test', () => HttpResponse.json({ result: [row()] }, { headers: { 'X-Total-Count': '1' } })),
      http.post(`/api/v1/workflow/${WF}/tests/run`, async ({ request }) => {
        runBody = await request.json();
        return HttpResponse.json({
          result: {
            results: [{ sys_id: 't1', name: 'new incident', passed: false, mismatches: [{ path: 'values.state', expected: '2', actual: '1' }] }],
          },
        });
      }),
      http.patch('/api/v1/table/sys_workflow_test/t1', async ({ request }) => {
        patched = await request.json();
        return HttpResponse.json({ result: row({ active: false }) });
      }),
    );
    renderWithShell('/app/x', [{ path: '/app/x', element: <TestPanel workflowId={WF} definition={definition} onClose={() => undefined} /> }]);
    const cell = await screen.findByText('new incident');
    const tr = cell.closest('tr') as HTMLElement;
    expect(within(tr).getByText(t('workflow.tests.passed'))).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: t('workflow.tests.runAll') }));
    expect(await screen.findByText(t('workflow.tests.someFailed', { n: 1 }))).toBeInTheDocument();
    const list = screen.getByRole('list', { name: t('workflow.tests.mismatches', { name: 'new incident' }) });
    expect(list).toHaveTextContent('values.state');
    expect(list).toHaveTextContent(t('workflow.tests.mismatch', { expected: '2', actual: '1' }));
    expect(runBody).toEqual({ definition });

    fireEvent.click(within(tr).getByRole('checkbox', { name: t('workflow.tests.activeOf', { name: 'new incident' }) }));
    await waitFor(() => expect(patched).toEqual({ active: false }));
  });

  it('기대 결과는 JSON 객체만 저장한다', async () => {
    let patched: unknown = null;
    server.use(
      http.get('/api/v1/table/sys_workflow_test', () => HttpResponse.json({ result: [row()] }, { headers: { 'X-Total-Count': '1' } })),
      http.patch('/api/v1/table/sys_workflow_test/t1', async ({ request }) => {
        patched = await request.json();
        return HttpResponse.json({ result: row() });
      }),
    );
    renderWithShell('/app/x', [{ path: '/app/x', element: <TestPanel workflowId={WF} definition={definition} onClose={() => undefined} /> }]);
    fireEvent.click(await screen.findByRole('button', { name: t('workflow.tests.editExpected') }));
    const box = screen.getByLabelText(t('workflow.tests.expected'));
    fireEvent.change(box, { target: { value: '[1]' } });
    expect(screen.getByText(t('workflow.tests.badJson'))).toBeInTheDocument();
    fireEvent.change(box, { target: { value: '{"status": "cancelled"}' } });
    fireEvent.click(screen.getByRole('button', { name: t('form.save') }));
    await waitFor(() => expect(patched).toEqual({ expected: { status: 'cancelled' } }));
  });
});

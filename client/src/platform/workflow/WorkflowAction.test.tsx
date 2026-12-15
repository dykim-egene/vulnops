import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ActionDefinition, ActionSummary, WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { ActionDesignerPage } from './ActionDesignerPage';
import { ActionListPage } from './ActionListPage';
import { actionProblemPath, actionToWorkflow, workflowToAction } from './model';
import { WorkflowDesignerPage } from './WorkflowDesignerPage';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ACT = '66666666-6666-4666-8666-666666666666';
const WF = '44444444-4444-4444-8444-444444444444';

const summary = (over: Partial<ActionSummary> = {}): ActionSummary => ({
  sys_id: ACT,
  name: 'create_ticket',
  label: 'Create ticket',
  active: true,
  version: 2,
  inputs: [
    { name: 'title', type: 'string', mandatory: true },
    { name: 'prefix', type: 'string', mandatory: false },
  ],
  outputs: [{ path: 'ticket', type: 'string', label: 'Ticket' }],
  used_by: 1,
  ...over,
});

const actionDef = (): ActionDefinition => ({
  inputs: [{ name: 'title', type: 'string', mandatory: true, choices: ['a', 'b'] }],
  steps: [{ id: 'log', type: 'action', action: 'log', inputs: { message: '{{inputs.title}}' } }],
  outputs: [{ name: 'ticket', type: 'string', value: '{{inputs.title}}' }],
});

describe('액션 정의 변환', () => {
  it('액션 정의와 설계 화면 정의를 오간다', () => {
    const wf = actionToWorkflow(actionDef());
    expect(wf.stages).toHaveLength(1);
    expect(wf.stages[0]?.steps).toEqual(actionDef().steps);
    expect(wf.action?.inputs[0]?.name).toBe('title');
    expect(workflowToAction(wf)).toEqual(actionDef());
  });

  it('검사 경로를 설계 화면 경로로 바꾼다', () => {
    expect(actionProblemPath('inputs[0].name')).toBe('trigger.inputs[0].name');
    expect(actionProblemPath('outputs[1].value')).toBe('trigger.outputs[1].value');
    expect(actionProblemPath('steps[0].inputs.message')).toBe('stages[0].steps[0].inputs.message');
  });
});

describe('액션 목록', () => {
  it('상태·버전·사용 수를 보여 주고 삭제 실패 메시지를 보여 준다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    server.use(
      http.get('/api/v1/workflow/action', () =>
        HttpResponse.json({
          result: { actions: [summary(), summary({ sys_id: 'a2', name: 'draft_only', label: null, version: null, used_by: 0 })] },
        }),
      ),
      http.delete(`/api/v1/table/sys_workflow_action/${ACT}`, () =>
        HttpResponse.json({ status: 409, code: 'WORKFLOW_ACTION_IN_USE', detail: 'In use by Assign incidents' }, { status: 409 }),
      ),
    );
    renderWithShell('/app/workflow-actions', [{ path: '/app/workflow-actions', element: <ActionListPage /> }]);
    const link = await screen.findByRole('link', { name: 'Create ticket (create_ticket)' });
    expect(link).toHaveAttribute('href', `/app/workflow-action/${ACT}`);
    const row = link.closest('tr') as HTMLElement;
    expect(within(row).getByText(t('workflow.status.published'))).toBeInTheDocument();
    expect(within(row).getByText('v2')).toBeInTheDocument();
    const draftRow = screen.getByRole('link', { name: 'draft_only' }).closest('tr') as HTMLElement;
    expect(within(draftRow).getByText(t('workflow.status.draft'))).toBeInTheDocument();

    fireEvent.click(within(row).getByRole('button', { name: t('workflow.actions.delete') }));
    expect(await screen.findByRole('alert')).toHaveTextContent('In use by Assign incidents');
  });

  it('새 액션을 만들면 편집 화면으로 간다', async () => {
    let created: unknown = null;
    server.use(
      http.get('/api/v1/workflow/action', () => HttpResponse.json({ result: { actions: [] } })),
      http.post('/api/v1/table/sys_workflow_action', async ({ request }) => {
        created = await request.json();
        return HttpResponse.json({ result: { sys_id: 'new-act' } }, { status: 201 });
      }),
    );
    renderWithShell('/app/workflow-actions', [
      { path: '/app/workflow-actions', element: <ActionListPage /> },
      { path: '/app/workflow-action/:id', element: <p>editor</p> },
    ]);
    expect(await screen.findByText(t('workflow.actions.empty'))).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('workflow.actions.new') }));
    fireEvent.change(screen.getByLabelText(t('workflow.field.name')), { target: { value: 'notify_owner' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.list.create') }));
    await waitFor(() => expect(location()).toBe('/app/workflow-action/new-act'));
    expect(created).toEqual({ name: 'notify_owner' });
  });
});

describe('액션 편집', () => {
  function serve(
    opts: { onSave?: (b: unknown) => void; onTest?: (b: unknown) => void; onPublish?: (b: unknown) => void; problems?: unknown[] } = {},
  ) {
    server.use(
      http.get(`/api/v1/table/sys_workflow_action/${ACT}`, () =>
        HttpResponse.json({
          result: { name: { value: 'create_ticket', display_value: 'create_ticket' }, current_version: { value: 'v1', display_value: '1' } },
        }),
      ),
      http.get(`/api/v1/workflow/action/${ACT}/draft`, () => HttpResponse.json({ result: { definition: actionDef(), mod_count: 2 } })),
      http.get(`/api/v1/workflow/action/${ACT}/versions`, () =>
        HttpResponse.json({ result: { versions: [{ sys_id: 'v1', version: 1, notes: 'first', published_by: 'admin', published_on: null }] } }),
      ),
      http.get(`/api/v1/workflow/action/${ACT}/usage`, () =>
        HttpResponse.json({ result: { workflows: [{ sys_id: WF, name: 'Assign incidents' }] } }),
      ),
      http.put(`/api/v1/workflow/action/${ACT}/draft`, async ({ request }) => {
        const body = (await request.json()) as { definition: ActionDefinition };
        opts.onSave?.(body);
        return HttpResponse.json({ result: { definition: body.definition, mod_count: 3 } });
      }),
      http.post(`/api/v1/workflow/action/${ACT}/validate`, () => HttpResponse.json({ result: { errors: opts.problems ?? [] } })),
      http.post(`/api/v1/workflow/action/${ACT}/values`, () =>
        HttpResponse.json({ result: { values: [{ path: 'inputs.title', type: 'string', label: 'title' }] } }),
      ),
      http.post(`/api/v1/workflow/action/${ACT}/simulate`, async ({ request }) => {
        opts.onTest?.(await request.json());
        return HttpResponse.json({
          result: { started: true, status: 'complete', steps: [], changes: [], effects: [], outputs: { ticket: 'Disk full' } },
        });
      }),
      http.post(`/api/v1/workflow/action/${ACT}/publish`, async ({ request }) => {
        opts.onPublish?.(await request.json());
        return HttpResponse.json({ result: { sys_id: 'v2', version: 2, notes: 'n', published_by: 'admin', published_on: null } }, { status: 201 });
      }),
    );
  }
  const open = () => renderWithShell(`/app/workflow-action/${ACT}`, [{ path: '/app/workflow-action/:id', element: <ActionDesignerPage /> }]);

  it('입력·출력을 편집하고 허용한 스텝만 넣어 저장한다', async () => {
    let saved: { definition: ActionDefinition; mod_count: number } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    open();
    expect(await screen.findByRole('link', { name: 'Assign incidents' })).toHaveAttribute('href', `/app/workflow-designer/${WF}`);
    // 위 카드는 입력·출력, 단계 추가는 없다
    expect(screen.getByRole('button', { name: t('workflow.actionDesigner.io'), pressed: true })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: t('workflow.designer.addStage') })).not.toBeInTheDocument();
    const add = screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement;
    const kinds = within(add)
      .getAllByRole('option')
      .map((o) => (o as HTMLOptionElement).value);
    expect(kinds).toContain('if');
    expect(kinds).toContain('try');
    expect(kinds).not.toContain('user_task');
    expect(kinds).not.toContain('custom_action');
    expect(kinds).not.toContain('subflow');

    fireEvent.click(screen.getByRole('button', { name: t('workflow.actionDesigner.addInput') }));
    const input2 = screen.getByRole('group', { name: t('workflow.actionDesigner.input', { n: 2 }) });
    fireEvent.change(within(input2).getByLabelText(t('workflow.variable.name')), { target: { value: 'prefix' } });
    fireEvent.change(within(input2).getByLabelText(t('workflow.actionDesigner.default')), { target: { value: 'INC' } });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    await waitFor(() => expect(saved).not.toBeNull());
    const def = (saved as unknown as { definition: ActionDefinition }).definition;
    expect(def.inputs[1]).toEqual({ name: 'prefix', type: 'string', default: 'INC' });
    expect(def.steps).toEqual(actionDef().steps);
    expect(def).not.toHaveProperty('stages');
  });

  it('검사 오류를 입력·출력 카드에 표시한다', async () => {
    serve({ problems: [{ path: 'outputs[0].value', code: 'UNKNOWN_VALUE', message: 'Unknown value' }] });
    open();
    await screen.findByRole('link', { name: 'Assign incidents' });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.validate') }));
    expect(await screen.findByText(t('workflow.designer.problemCount', { n: 1 }))).toBeInTheDocument();
    expect(screen.getByText('Unknown value')).toBeInTheDocument();
  });

  it('입력을 넣어 시험하고 출력을 보여 준다', async () => {
    let tested: { inputs: Record<string, unknown> } | null = null;
    serve({ onTest: (b) => (tested = b as typeof tested) });
    open();
    await screen.findByRole('link', { name: 'Assign incidents' });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.actionDesigner.test') }));
    const dialog = screen.getByRole('dialog', { name: t('workflow.actionTest.title') });
    fireEvent.change(within(dialog).getByRole('combobox'), { target: { value: 'b' } });
    fireEvent.click(within(dialog).getByRole('button', { name: t('workflow.sim.run') }));
    expect(await within(dialog).findByLabelText(t('workflow.actionTest.outputs'))).toHaveTextContent('Disk full');
    expect((tested as unknown as { inputs: Record<string, unknown> }).inputs).toEqual({ title: 'b' });
  });

  it('관리자는 메모를 넣어 게시한다', async () => {
    let published: unknown = null;
    serve({ onPublish: (b) => (published = b) });
    open();
    await screen.findByRole('link', { name: 'Assign incidents' });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.publish') }));
    fireEvent.change(screen.getByLabelText(t('workflow.publish.notes')), { target: { value: 'first' } });
    fireEvent.click(screen.getAllByRole('button', { name: t('workflow.designer.publish') }).at(-1) as HTMLElement);
    expect(await screen.findByText(t('workflow.publish.done', { version: 2 }))).toBeInTheDocument();
    expect(published).toEqual({ notes: 'first' });
  });
});

describe('워크플로우 설계의 사용자 정의 액션 스텝', () => {
  it('게시한 액션을 고르면 입력 칸이 생기고 저장된다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    const def: WorkflowDefinition = { trigger: { type: 'record_created', table: 'incident' }, stages: [{ id: 'main', steps: [] }] };
    server.use(
      http.get(`/api/v1/table/sys_workflow/${WF}`, () =>
        HttpResponse.json({
          result: { name: { value: 'Assign incidents', display_value: 'Assign incidents' }, current_version: { value: '', display_value: '' } },
        }),
      ),
      http.get(`/api/v1/workflow/${WF}/draft`, () => HttpResponse.json({ result: { definition: def, mod_count: 1 } })),
      http.get(`/api/v1/workflow/${WF}/versions`, () => HttpResponse.json({ result: { versions: [] } })),
      http.get('/api/v1/workflow/action', () =>
        HttpResponse.json({ result: { actions: [summary(), summary({ sys_id: 'a2', name: 'draft_only', label: null, version: null })] } }),
      ),
      http.put(`/api/v1/workflow/${WF}/draft`, async ({ request }) => {
        const body = (await request.json()) as { definition: WorkflowDefinition };
        saved = body;
        return HttpResponse.json({ result: { definition: body.definition, mod_count: 2 } });
      }),
    );
    renderWithShell(`/app/workflow-designer/${WF}`, [{ path: '/app/workflow-designer/:id', element: <WorkflowDesignerPage /> }]);
    const add = (await screen.findAllByRole('combobox', { name: t('workflow.designer.addStep') }))[0] as HTMLElement;
    fireEvent.change(add, { target: { value: 'custom_action' } });
    const select = await screen.findByLabelText(t('workflow.customAction.action'));
    const options = within(select)
      .getAllByRole('option')
      .map((o) => (o as HTMLOptionElement).value);
    await waitFor(() => expect(within(select).getAllByRole('option').length).toBeGreaterThan(1));
    expect(within(select).queryByRole('option', { name: 'draft_only' })).not.toBeInTheDocument();
    expect(options).not.toContain('draft_only');
    fireEvent.change(select, { target: { value: 'create_ticket' } });
    const inputs = screen.getByRole('group', { name: t('workflow.customAction.inputs') });
    fireEvent.change(within(inputs).getByLabelText('title *'), { target: { value: '{{record.short_description}}' } });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    await waitFor(() => expect(saved).not.toBeNull());
    const step = (saved as unknown as { definition: WorkflowDefinition }).definition.stages[0]?.steps[0];
    expect(step).toEqual({ id: 'call', type: 'custom_action', action: 'create_ticket', inputs: { title: '{{record.short_description}}' } });
  });
});

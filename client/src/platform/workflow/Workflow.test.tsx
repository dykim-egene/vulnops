import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import type { SimulationResult, WorkflowDefinition, WorkflowSummary } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { WorkflowDesignerPage } from './WorkflowDesignerPage';
import { WorkflowListPage } from './WorkflowListPage';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const WF = '44444444-4444-4444-8444-444444444444';
const V1 = '55555555-5555-4555-8555-555555555555';

const summary = (over: Partial<WorkflowSummary> = {}): WorkflowSummary => ({
  sys_id: WF,
  name: 'Assign incidents',
  table_name: 'incident',
  trigger: 'record_created',
  status: 'published',
  version: 1,
  has_draft: true,
  running: 2,
  errors: 1,
  ...over,
});

const definition = (): WorkflowDefinition => ({
  trigger: { type: 'record_created', table: 'incident' },
  stages: [
    {
      id: 'main',
      label: 'Main',
      steps: [{ id: 'find', type: 'action', action: 'lookup_record', inputs: { table: 'sys_user', query: 'active=true' } }],
    },
  ],
});

describe('워크플로우 목록', () => {
  it('상태·버전·건수를 보여 주고 복사하면 새 워크플로우 설계로 간다', async () => {
    let copied: unknown = null;
    server.use(
      http.get('/api/v1/workflow', () => HttpResponse.json({ result: { workflows: [summary()] } })),
      http.post(`/api/v1/workflow/${WF}/copy`, async ({ request }) => {
        copied = await request.json();
        return HttpResponse.json({ result: { sys_id: 'new-wf' } }, { status: 201 });
      }),
    );
    renderWithShell('/app/workflows', [
      { path: '/app/workflows', element: <WorkflowListPage /> },
      { path: '/app/workflow-designer/:id', element: <p>designer</p> },
    ]);
    const link = await screen.findByRole('link', { name: 'Assign incidents' });
    expect(link).toHaveAttribute('href', `/app/workflow-designer/${WF}`);
    const row = link.closest('tr') as HTMLElement;
    expect(within(row).getByText(t('workflow.status.published'))).toBeInTheDocument();
    expect(within(row).getByText('v1')).toBeInTheDocument();
    expect(within(row).getByText(t('workflow.list.draftPending'))).toBeInTheDocument();
    expect(within(row).getByRole('button', { name: t('workflow.list.deactivate') })).toBeInTheDocument();

    fireEvent.click(within(row).getByRole('button', { name: t('workflow.list.copy') }));
    const input = screen.getByLabelText(t('workflow.list.copyName', { name: 'Assign incidents' }));
    fireEvent.change(input, { target: { value: 'Assign problems' } });
    fireEvent.click(screen.getAllByRole('button', { name: t('workflow.list.copy') })[0] as HTMLElement);
    await waitFor(() => expect(location()).toBe('/app/workflow-designer/new-wf'));
    expect(copied).toEqual({ name: 'Assign problems' });
  });
});

describe('워크플로우 설계', () => {
  function serve(
    opts: {
      onSave?: (body: unknown) => void;
      problems?: unknown[];
      simulation?: SimulationResult;
      onPublish?: (body: unknown) => void;
      onSimulate?: (body: unknown) => void;
    } = {},
  ) {
    server.use(
      http.get(`/api/v1/table/sys_workflow/${WF}`, () =>
        HttpResponse.json({
          result: {
            name: { value: 'Assign incidents', display_value: 'Assign incidents' },
            current_version: { value: V1, display_value: '1' },
          },
        }),
      ),
      http.get(`/api/v1/workflow/${WF}/draft`, () => HttpResponse.json({ result: { definition: definition(), mod_count: 3 } })),
      http.get(`/api/v1/workflow/${WF}/versions`, () =>
        HttpResponse.json({ result: { versions: [{ sys_id: V1, version: 1, notes: 'first', published_by: 'admin', published_on: null }] } }),
      ),
      http.get(`/api/v1/workflow/${WF}/versions/1`, () =>
        HttpResponse.json({
          result: { sys_id: V1, version: 1, notes: 'first', published_by: 'admin', published_on: null, definition: definition() },
        }),
      ),
      http.put(`/api/v1/workflow/${WF}/draft`, async ({ request }) => {
        const body = (await request.json()) as { definition: WorkflowDefinition };
        opts.onSave?.(body);
        return HttpResponse.json({ result: { definition: body.definition, mod_count: 4 } });
      }),
      http.post(`/api/v1/workflow/${WF}/validate`, () => HttpResponse.json({ result: { errors: opts.problems ?? [] } })),
      http.post(`/api/v1/workflow/${WF}/values`, () =>
        HttpResponse.json({ result: { values: [{ path: 'record.short_description', type: 'string', label: 'Short description' }] } }),
      ),
      http.post(`/api/v1/workflow/${WF}/simulate`, async ({ request }) => {
        opts.onSimulate?.(await request.json());
        return HttpResponse.json({ result: opts.simulation });
      }),
      http.post(`/api/v1/workflow/${WF}/publish`, async ({ request }) => {
        opts.onPublish?.(await request.json());
        return HttpResponse.json({ result: { sys_id: 'v2', version: 2, notes: 'n', published_by: 'admin', published_on: null } }, { status: 201 });
      }),
    );
  }

  /** 카드의 선택 버튼 (손잡이·삭제 버튼과 구분) */
  const card = (label: string, id: string) => new RegExp(`^${label} ${id}`);
  const findCard = () => card(t('workflow.action.lookup_record'), 'find');

  const open = () => renderWithShell(`/app/workflow-designer/${WF}`, [{ path: '/app/workflow-designer/:id', element: <WorkflowDesignerPage /> }]);

  it('스텝을 넣고 값 선택기로 값을 넣은 뒤 초안을 저장한다', async () => {
    let saved: { definition: WorkflowDefinition; mod_count: number } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.designer.addStep') }), { target: { value: 'update_record' } });
    // 새 스텝이 선택되고 설정 패널에 나온다
    expect(screen.getByRole('button', { name: card(t('workflow.action.update_record'), 'update'), pressed: true })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('workflow.action.addValue') }));
    fireEvent.click(screen.getAllByRole('button', { name: t('workflow.picker.open') }).at(-1) as HTMLElement);
    fireEvent.click(await screen.findByRole('button', { name: /record\.short_description/ }));
    expect(screen.getByText(t('workflow.designer.unsaved'), { exact: false })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    expect(saved).not.toBeNull();
    const body = saved as unknown as { definition: WorkflowDefinition; mod_count: number };
    expect(body.mod_count).toBe(3);
    expect(body.definition.stages[0]?.steps[1]).toEqual({
      id: 'update',
      type: 'action',
      action: 'update_record',
      inputs: { values: { field: '{{record.short_description}}' } },
    });
  });

  it('REST 스텝의 오류 처리를 재시도로 바꾸고 try 안에 스텝을 넣는다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'try' } });
    expect(screen.getByText(t('workflow.try.hint'))).toBeInTheDocument();
    // 추가 목록 순서: try 본문, catch, 단계
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'rest' } });
    fireEvent.change(screen.getByRole('textbox', { name: t('workflow.rest.api') }), { target: { value: 'global.TicketApi' } });
    fireEvent.change(screen.getByRole('textbox', { name: t('workflow.rest.function') }), { target: { value: 'create' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.onError.action') }), { target: { value: 'retry' } });
    expect(screen.getByRole('spinbutton', { name: t('workflow.onError.attempts') })).toHaveValue(3);
    fireEvent.click(screen.getByRole('checkbox', { name: t('workflow.rest.retrySafe') }));

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    const body = saved as unknown as { definition: WorkflowDefinition };
    expect(body.definition.stages[0]?.steps[1]).toEqual({
      id: 'try',
      type: 'try',
      steps: [
        {
          id: 'rest',
          type: 'action',
          action: 'rest',
          inputs: { api: 'global.TicketApi', function: 'create', retry_safe: true },
          on_error: { action: 'retry', attempts: 3, interval: 60 },
        },
      ],
      catch: [],
    });
  });

  it('항목마다 반복과 기다리기를 설정해 저장한다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'for_each' } });
    fireEvent.change(screen.getByRole('textbox', { name: t('workflow.loop.items') }), { target: { value: '{{steps.find.sys_ids}}' } });
    // 추가 목록 순서: 반복 본문, 단계
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'wait' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.wait.mode') }), { target: { value: 'condition' } });
    fireEvent.change(screen.getByRole('textbox', { name: t('workflow.wait.recordCondition') }), { target: { value: 'state=done' } });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    const body = saved as unknown as { definition: WorkflowDefinition };
    expect(body.definition.stages[0]?.steps[1]).toEqual({
      id: 'each',
      type: 'for_each',
      items: '{{steps.find.sys_ids}}',
      steps: [{ id: 'wait', type: 'wait', mode: 'condition', timeout: 86400, condition: 'state=done' }],
    });
  });

  it('예약 트리거의 일정과 이벤트 트리거를 설정해 저장한다', async () => {
    const saved: { definition: WorkflowDefinition }[] = [];
    serve({ onSave: (b) => saved.push(b as { definition: WorkflowDefinition }) });
    open();
    await screen.findByRole('button', { name: findCard() });
    const panel = screen.getByRole('complementary', { name: t('workflow.designer.settings') });
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.type') }), { target: { value: 'scheduled' } });
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.schedule.type') }), { target: { value: 'weekly' } });
    fireEvent.change(within(panel).getByRole('textbox', { name: new RegExp(`^${t('workflow.schedule.daysOfWeek')}`) }), { target: { value: '1,3' } });
    fireEvent.change(within(panel).getByRole('textbox', { name: t('workflow.schedule.runTime') }), { target: { value: '08:30' } });
    // 사용자의 저장이 아니므로 저장 경로·Role은 고르지 않는다
    expect(within(panel).queryByRole('combobox', { name: t('workflow.trigger.source') })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    expect(saved[0]?.definition.trigger).toEqual({
      type: 'scheduled',
      table: 'incident',
      schedule: { type: 'weekly', days_of_week: '1,3', run_time: '08:30' },
    });

    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.type') }), { target: { value: 'event' } });
    expect(within(panel).queryByRole('group', { name: t('workflow.schedule.title') })).not.toBeInTheDocument();
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.eventName') }), { target: { value: 'incident.closed' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    await waitFor(() => expect(saved).toHaveLength(2));
    expect(saved[1]?.definition.trigger).toEqual({ type: 'event', table: 'incident', event: 'incident.closed' });
  });

  it('SLA 트리거는 정의와 기준점을 고르고 테이블은 정의를 따른다', async () => {
    const saved: { definition: WorkflowDefinition }[] = [];
    serve({ onSave: (b) => saved.push(b as { definition: WorkflowDefinition }) });
    server.use(
      http.get('/api/v1/table/sys_sla', () =>
        HttpResponse.json({
          result: [
            { name: 'P1 resolve', table_name: 'problem', thresholds: '75, 50' },
            { name: 'Reply', table_name: 'incident', thresholds: null },
          ],
        }),
      ),
    );
    open();
    await screen.findByRole('button', { name: findCard() });
    const panel = screen.getByRole('complementary', { name: t('workflow.designer.settings') });
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.type') }), { target: { value: 'sla' } });
    await within(panel).findByRole('option', { name: 'P1 resolve' });
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.slaName') }), { target: { value: 'P1 resolve' } });
    const at = within(panel).getByRole('combobox', { name: new RegExp(`^${t('workflow.trigger.slaAt')}`) });
    // 100%는 정의에 없어도 고를 수 있다
    expect(within(at).getAllByRole('option').map((o) => o.textContent)).toEqual(['', '50%', '75%', t('workflow.trigger.slaBreached', { percent: 100 })]);
    expect(at).toHaveValue('100');
    fireEvent.change(at, { target: { value: '75' } });
    expect(within(panel).getByRole('textbox', { name: t('workflow.field.table') })).toHaveAttribute('readonly');
    expect(within(panel).queryByRole('combobox', { name: t('workflow.trigger.source') })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    await waitFor(() => expect(saved).toHaveLength(1));
    expect(saved[0]?.definition.trigger).toEqual({ type: 'sla', table: 'problem', sla: 'P1 resolve', at: 75 });

    // 기준점이 없는 정의로 바꾸면 초과로 돌아간다
    fireEvent.change(within(panel).getByRole('combobox', { name: t('workflow.trigger.slaName') }), { target: { value: 'Reply' } });
    expect(at).toHaveValue('100');
  });

  it('parallel 갈래를 늘리고 갈래 안에 하위 워크플로우를 넣어 저장한다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'parallel' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.parallel.mode') }), { target: { value: 'any' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.parallel.addBranch') }));
    expect(screen.getByRole('button', { name: t('workflow.parallel.removeBranch', { n: 1 }) })).toBeEnabled();
    // 추가 목록 순서: 갈래 1·2·3, 단계
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[1] as HTMLElement, { target: { value: 'subflow' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.subflow.workflow') }), { target: { value: 'notify_owner' } });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    const body = saved as unknown as { definition: WorkflowDefinition };
    expect(body.definition.stages[0]?.steps[1]).toEqual({
      id: 'parallel',
      type: 'parallel',
      mode: 'any',
      branches: [{ steps: [] }, { steps: [{ id: 'subflow', type: 'subflow', workflow: 'notify_owner', inputs: {} }] }, { steps: [] }],
    });
  });

  it('하위 작업 스텝과 작업 기한을 설정해 저장한다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    serve({ onSave: (b) => (saved = b as typeof saved) });
    server.use(http.get('/api/v1/table/sys_work_calendar', () => HttpResponse.json({ result: [{ sys_id: 'cal1', name: 'Weekdays' }] })));
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.designer.addStep') }), { target: { value: 'sub_tasks' } });
    fireEvent.change(screen.getByLabelText(t('workflow.field.table')), { target: { value: 'x_vuln_fix' } });
    fireEvent.change(screen.getByLabelText(t('workflow.subTasks.parentField')), { target: { value: 'parent' } });
    fireEvent.change(screen.getByLabelText(t('workflow.subTasks.completeWhen')), { target: { value: 'state=done' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.parallel.mode') }), { target: { value: 'any' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.subTasks.addRecord') }));
    expect(screen.getByRole('button', { name: t('workflow.subTasks.removeRecord', { n: 2 }) })).toBeEnabled();

    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'user_task' } });
    fireEvent.click(screen.getByRole('checkbox', { name: t('workflow.due.enabled') }));
    fireEvent.change(screen.getByLabelText(t('workflow.due.hours')), { target: { value: '8' } });
    await screen.findByRole('option', { name: 'Weekdays' });
    fireEvent.change(screen.getByRole('combobox', { name: new RegExp(`^${t('workflow.calendar')}`) }), { target: { value: 'Weekdays' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.due.action') }), { target: { value: 'go_to_stage' } });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    const steps = (saved as unknown as { definition: WorkflowDefinition }).definition.stages[0]?.steps ?? [];
    expect(steps.find((x) => x.type === 'sub_tasks')).toEqual({
      id: 'subtasks',
      type: 'sub_tasks',
      table: 'x_vuln_fix',
      parent_field: 'parent',
      complete_when: 'state=done',
      mode: 'any',
      records: [{ values: {} }, { values: {} }],
    });
    expect(steps.find((x) => x.type === 'user_task')).toMatchObject({ due: { after_hours: 8, calendar: 'Weekdays', action: 'go_to_stage' } });
  });

  it('시간 대기에 업무 시간표를 고르고, 다른 방식으로 바꾸면 지운다', async () => {
    const saved: { definition: WorkflowDefinition }[] = [];
    serve({ onSave: (b) => saved.push(b as { definition: WorkflowDefinition }) });
    server.use(http.get('/api/v1/table/sys_work_calendar', () => HttpResponse.json({ result: [{ sys_id: 'cal1', name: 'Weekdays' }] })));
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getAllByRole('combobox', { name: t('workflow.designer.addStep') })[0] as HTMLElement, { target: { value: 'wait' } });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.wait.mode') }), { target: { value: 'duration' } });
    await screen.findByRole('option', { name: 'Weekdays' });
    fireEvent.change(screen.getByRole('combobox', { name: new RegExp(`^${t('workflow.calendar')}`) }), { target: { value: 'Weekdays' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    await waitFor(() => expect(saved).toHaveLength(1));
    const steps = saved[0]?.definition.stages.flatMap((x) => x.steps) ?? [];
    expect(steps.find((x) => x.type === 'wait')).toEqual({ id: 'wait', type: 'wait', mode: 'duration', seconds: 3600, calendar: 'Weekdays' });

    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.wait.mode') }), { target: { value: 'field' } });
    expect(screen.queryByRole('combobox', { name: new RegExp(`^${t('workflow.calendar')}`) })).not.toBeInTheDocument();
  });

  it('다른 스텝과 같은 id로는 바꾸지 않고, 입력을 마치면 바꾼다', async () => {
    serve();
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.designer.addStep') }), { target: { value: 'update_record' } });
    const id = screen.getByLabelText(t('workflow.field.id'));
    fireEvent.change(id, { target: { value: 'find' } });
    expect(screen.getByText(t('workflow.designer.duplicateId', { id: 'find' }))).toBeInTheDocument();
    fireEvent.blur(id);
    expect(id).toHaveValue('update');
    fireEvent.change(id, { target: { value: 'assign' } });
    fireEvent.keyDown(id, { key: 'Enter' });
    expect(screen.getByRole('button', { name: card(t('workflow.action.update_record'), 'assign'), pressed: true })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: findCard() })).toBeInTheDocument();
  });

  it('작업 스텝의 담당자·결과를 설정하고 모의 실행에서 결과를 고른다', async () => {
    let saved: { definition: WorkflowDefinition } | null = null;
    let simulated: { outcomes?: Record<string, string> } | null = null;
    serve({
      onSave: (b) => (saved = b as typeof saved),
      onSimulate: (b) => (simulated = b as typeof simulated),
      simulation: { started: false, timed_out: false, system_steps: [], steps: [], changes: [], effects: [] },
    });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.change(screen.getByRole('combobox', { name: t('workflow.designer.addStep') }), { target: { value: 'user_task' } });
    const panel = screen.getByRole('complementary', { name: t('workflow.designer.settings') });
    fireEvent.change(within(panel).getByLabelText(t('workflow.task.label')), { target: { value: 'Review' } });
    fireEvent.change(within(panel).getByLabelText(t('workflow.assignee.value')), { target: { value: 'Service Desk' } });
    fireEvent.change(within(panel).getByLabelText(t('workflow.assignee.fallback')), { target: { value: 'Service Desk' } });
    const first = within(panel).getByRole('group', { name: t('workflow.task.outcome', { n: 1 }) });
    fireEvent.change(within(first).getByLabelText(t('workflow.field.label')), { target: { value: 'Done' } });
    fireEvent.click(within(panel).getByRole('button', { name: t('workflow.task.addOutcome') }));
    const second = within(panel).getByRole('group', { name: t('workflow.task.outcome', { n: 2 }) });
    fireEvent.change(within(second).getByLabelText(t('workflow.field.label')), { target: { value: 'Return' } });
    fireEvent.change(within(second).getByLabelText(t('workflow.goToStage.stage')), { target: { value: 'main' } });
    fireEvent.click(within(second).getByLabelText(t('workflow.task.commentRequired')));
    expect(screen.getByRole('button', { name: card(`${t('workflow.step.user_task')}: Review`, 'task'), pressed: true })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.save') }));
    expect(await screen.findByText(t('workflow.designer.saved'))).toBeInTheDocument();
    expect((saved as unknown as { definition: WorkflowDefinition }).definition.stages[0]?.steps[1]).toEqual({
      id: 'task',
      type: 'user_task',
      label: 'Review',
      assignee: { type: 'group', value: 'Service Desk', fallback_group: 'Service Desk' },
      outcomes: [
        { id: 'done', label: 'Done' },
        { id: 'outcome', label: 'Return', go_to_stage: 'main', comment_required: true },
      ],
    });

    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.simulate') }));
    fireEvent.change(screen.getByLabelText(t('workflow.sim.outcomeOf', { step: 'task' })), { target: { value: 'outcome' } });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.sim.run') }));
    await waitFor(() => expect(simulated).not.toBeNull());
    expect((simulated as unknown as { outcomes: Record<string, string> }).outcomes).toEqual({ task: 'outcome' });
  });

  it('검사 문제를 카드에 표시하고 고르면 설정 패널에 보여 준다', async () => {
    serve({ problems: [{ path: 'stages[0].steps[0].inputs.table', code: 'UNKNOWN_TABLE', message: 'Table sys_usr does not exist' }] });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.validate') }));
    expect(await screen.findByText(t('workflow.designer.problemCount', { n: 1 }))).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: findCard() }));
    const panel = screen.getByRole('complementary', { name: t('workflow.designer.settings') });
    expect(within(panel).getByText('Table sys_usr does not exist')).toBeInTheDocument();
  });

  it('모의 실행 결과와 보내지 않은 것을 보여 준다', async () => {
    serve({
      simulation: {
        started: true,
        status: 'completed',
        timed_out: false,
        run_as: 'wf.runner',
        system_steps: [],
        steps: [
          {
            step_id: 'find',
            step_type: 'action',
            action: 'lookup_record',
            status: 'completed',
            inputs: { table: 'sys_user' },
            outputs: { found: true },
            error: null,
          },
        ],
        changes: [{ table: 'incident', sys_id: 'i1', operation: 'update', fields: { state: '2' } }],
        effects: [{ kind: 'email', target: 'a@example.com', summary: 'Assigned' }],
      },
    });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.simulate') }));
    fireEvent.click(screen.getByRole('button', { name: t('workflow.sim.run') }));
    const result = await screen.findByRole('status', { name: t('workflow.sim.result') });
    expect(within(result).getByText(t('workflow.sim.status', { status: t('workflow.run.completed') }))).toBeInTheDocument();
    expect(within(result).getByText(t('workflow.sim.runAs', { user: 'wf.runner' }))).toBeInTheDocument();
    expect(within(result).getByText('a@example.com')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('common.close') }));
    // 지나간 스텝을 카드에 표시한다
    expect(screen.getByRole('button', { name: new RegExp(`^${t('workflow.action.lookup_record')} find.*✓`) })).toBeInTheDocument();
  });

  it('admin은 차이를 보고 변경 내용을 넣어 게시한다', async () => {
    let published: unknown = null;
    serve({ onPublish: (b) => (published = b) });
    open();
    await screen.findByRole('button', { name: findCard() });
    fireEvent.click(screen.getByRole('button', { name: t('workflow.designer.publish') }));
    const dialog = await screen.findByRole('dialog', { name: t('workflow.publish.title') });
    expect(await within(dialog).findByText(t('admin.diff.none'))).toBeInTheDocument();
    fireEvent.change(within(dialog).getByLabelText(t('workflow.publish.notes')), { target: { value: 'Tidy up' } });
    fireEvent.click(within(dialog).getByRole('button', { name: t('workflow.publish.submit') }));
    await waitFor(() => expect(published).toEqual({ notes: 'Tidy up' }));
    expect(await screen.findByText(t('workflow.publish.done', { version: 2 }))).toBeInTheDocument();
  });
});

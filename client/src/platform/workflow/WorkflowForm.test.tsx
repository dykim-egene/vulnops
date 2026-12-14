import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { RecordWorkflow, RunHistory, TaskList, WorkflowTask } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { RunHistoryTab } from './RunHistoryTab';
import { TasksPage } from './TasksPage';
import { WorkflowBar } from './WorkflowBar';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const DOC = '33333333-3333-4333-8333-333333333333';
const TASK = '44444444-4444-4444-8444-444444444444';
const REQ = '55555555-5555-4555-8555-555555555555';

const task = (over: Partial<WorkflowTask> = {}): WorkflowTask => ({
  sys_id: TASK,
  label: 'Check the report',
  state: 'open',
  step_id: 't1',
  workflow: 'wf1',
  workflow_name: 'Incident flow',
  table_name: 'c_incident',
  document: DOC,
  display: 'INC0001',
  assignment_group: 'g1',
  assignment_group_name: 'Service desk',
  outcomes: [
    { id: 'accept', label: 'Accept', comment_required: false, mandatory_fields: ['note'], choose_next: false },
    { id: 'reject', label: 'Reject', comment_required: true, choose_next: false },
  ],
  created: '2026-12-10T01:00:00Z',
  can_complete: true,
  can_claim: false,
  can_assign: false,
  ...over,
});

const status = (over: Partial<RecordWorkflow> = {}): RecordWorkflow => ({
  runs: [],
  manual: [],
  tasks: [task()],
  progress: {
    run: 'r1',
    workflow: 'wf1',
    name: 'Incident flow',
    status: 'waiting',
    stages: [
      { id: 'new', label: 'New', state: 'done', completed_by: 'kim', completed_on: '2026-12-10T01:00:00Z' },
      { id: 'triage', label: 'Triage', state: 'current', assignee: 'Service desk', entered_on: '2026-12-10T01:00:00Z' },
      { id: 'done', label: 'Closed', state: 'pending' },
    ],
  },
  ...over,
});

const bar = (props: Partial<Parameters<typeof WorkflowBar>[0]> = {}) => (
  <WorkflowBar table="c_incident" sysId={DOC} dirty={false} fieldValues={() => ({})} onChanged={() => undefined} {...props} />
);

describe('업무 폼의 워크플로우 영역', () => {
  it('진행 표시줄은 지난 단계의 처리자, 현재 단계의 담당자, 남은 단계를 보이고 결재 중이면 결재 문서 링크를 둔다', async () => {
    const s = status();
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () =>
        HttpResponse.json({ result: { ...s, progress: s.progress && { ...s.progress, approval: REQ } } }),
      ),
    );
    renderWithShell('/x', [{ path: '/x', element: bar() }]);
    const stages = await screen.findByRole('list', { name: 'Incident flow' });
    const items = within(stages).getAllByRole('listitem');
    expect(items[0]).toHaveTextContent('kim');
    expect(items[1]).toHaveAttribute('aria-current', 'step');
    expect(items[1]).toHaveTextContent('Service desk');
    expect(items[2]).not.toHaveAttribute('aria-current');
    expect(screen.getByRole('link', { name: t('workflow.work.approval') })).toHaveAttribute('href', `/app/approvals/${REQ}`);
  });

  it('취소된 실행은 상태를 함께 보인다', async () => {
    const s = status({ tasks: [] });
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () =>
        HttpResponse.json({ result: { ...s, progress: s.progress && { ...s.progress, status: 'cancelled' } } }),
      ),
    );
    renderWithShell('/x', [{ path: '/x', element: bar() }]);
    expect(await screen.findByText(t('workflow.run.cancelled'))).toBeInTheDocument();
  });

  it('워크플로우가 없으면 아무것도 보이지 않는다', async () => {
    let asked = false;
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () => {
        asked = true;
        return HttpResponse.json({ result: { runs: [], manual: [], tasks: [], progress: null } });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: bar() }]);
    await waitFor(() => expect(asked).toBe(true));
    expect(screen.queryByRole('region', { name: t('workflow.work.progress') })).not.toBeInTheDocument();
  });

  it('결과 버튼은 폼에서 바꾼 필수 필드를 함께 보내고, 끝나면 폼을 다시 읽는다', async () => {
    let sent: unknown = null;
    const onChanged = vi.fn();
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () => HttpResponse.json({ result: status() })),
      http.post('/api/v1/workflow/task/:id/complete', async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ result: {} });
      }),
    );
    const fieldValues = vi.fn((names: string[]) => Object.fromEntries(names.map((n) => [n, 'checked'])));
    renderWithShell('/x', [{ path: '/x', element: bar({ fieldValues, onChanged }) }]);
    fireEvent.click(await screen.findByRole('button', { name: 'Accept' }));
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveTextContent('note');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Accept' }));
    await waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(sent).toEqual({ outcome: 'accept', fields: { note: 'checked' } });
    expect(fieldValues).toHaveBeenCalledWith(['note']);
  });

  it('의견이 필요한 결과는 의견을 쓰기 전에 보낼 수 없고, 서버 오류는 대화 상자에 보인다', async () => {
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () => HttpResponse.json({ result: status() })),
      http.post('/api/v1/workflow/task/:id/complete', () =>
        HttpResponse.json(
          { status: 400, code: 'VALIDATION', detail: 'Check the values', errors: [{ field: 'note', message: 'Required' }] },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    );
    renderWithShell('/x', [{ path: '/x', element: bar() }]);
    fireEvent.click(await screen.findByRole('button', { name: 'Reject' }));
    const dialog = screen.getByRole('dialog');
    const send = within(dialog).getByRole('button', { name: 'Reject' });
    expect(send).toBeDisabled();
    fireEvent.change(within(dialog).getByLabelText(t('workflow.work.commentsRequired')), { target: { value: 'duplicate' } });
    fireEvent.click(send);
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('note: Required');
  });

  it('저장하지 않은 변경이 있으면 확인을 받고, 취소하면 대화 상자를 열지 않는다', async () => {
    server.use(http.get('/api/v1/workflow/record/:table/:id', () => HttpResponse.json({ result: status() })));
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderWithShell('/x', [{ path: '/x', element: bar({ dirty: true }) }]);
    fireEvent.click(await screen.findByRole('button', { name: 'Accept' }));
    expect(confirm).toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('그룹 작업은 가져가고, 수동 워크플로우는 버튼으로 시작한다', async () => {
    const posts: string[] = [];
    server.use(
      http.get('/api/v1/workflow/record/:table/:id', () =>
        HttpResponse.json({
          result: status({ tasks: [task({ can_claim: true, can_complete: false })], manual: [{ sys_id: 'wf2', name: 'Escalate' }] }),
        }),
      ),
      http.post('/api/v1/workflow/task/:id/claim', ({ params }) => {
        posts.push(`claim:${String(params.id)}`);
        return HttpResponse.json({ result: {} });
      }),
      http.post('/api/v1/workflow/:id/start', async ({ params, request }) => {
        posts.push(`start:${String(params.id)}:${JSON.stringify(await request.json())}`);
        return HttpResponse.json({ result: { run: 'r2' } });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: bar() }]);
    expect(await screen.findByText(t('workflow.work.group', { name: 'Service desk' }))).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Accept' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('workflow.work.claim') }));
    fireEvent.click(screen.getByRole('button', { name: t('workflow.work.start', { name: 'Escalate' }) }));
    await waitFor(() => expect(posts).toHaveLength(2));
    expect(posts).toContain(`claim:${TASK}`);
    expect(posts).toContain(`start:wf2:${JSON.stringify({ table: 'c_incident', sys_id: DOC, inputs: {} })}`);
  });
});

describe('진행 기록 탭', () => {
  it('실행마다 들어간 단계와 끝낸 작업의 결과·처리자를 보인다', async () => {
    const runs: RunHistory[] = [
      {
        run: 'r1',
        name: 'Incident flow',
        status: 'completed',
        started_on: '2026-12-10T01:00:00Z',
        entries: [
          { type: 'stage', label: 'Triage', on: '2026-12-10T01:00:00Z' },
          { type: 'task', label: 'Check the report', outcome: 'Accept', by: 'kim', on: '2026-12-10T02:00:00Z' },
        ],
      },
    ];
    server.use(http.get('/api/v1/workflow/record/:table/:id/history', () => HttpResponse.json({ result: { runs } })));
    renderWithShell('/x', [{ path: '/x', element: <RunHistoryTab table="c_incident" sysId={DOC} /> }]);
    const rows = await screen.findAllByRole('row');
    expect(rows[1]).toHaveTextContent(t('workflow.work.entry.stage'));
    expect(rows[2]).toHaveTextContent('Accept');
    expect(rows[2]).toHaveTextContent('kim');
  });

  it('실행이 없으면 안내를 보인다', async () => {
    server.use(http.get('/api/v1/workflow/record/:table/:id/history', () => HttpResponse.json({ result: { runs: [] } })));
    renderWithShell('/x', [{ path: '/x', element: <RunHistoryTab table="c_incident" sysId={DOC} /> }]);
    expect(await screen.findByText(t('workflow.work.noRuns'))).toBeInTheDocument();
  });
});

describe('내 작업', () => {
  it('탭마다 작업을 보이고 대기 건수와 레코드 링크, 가져가기를 둔다', async () => {
    const filters: string[] = [];
    const claimed: string[] = [];
    server.use(
      http.get('/api/v1/workflow/task', ({ request }) => {
        const filter = new URL(request.url).searchParams.get('filter') ?? '';
        filters.push(filter);
        const list: TaskList = {
          tasks:
            filter === 'group'
              ? [task({ can_claim: true, label: 'Group task' })]
              : [task({ assigned_to_name: 'me', due_on: '2026-12-11T01:00:00Z', overdue: true })],
          counts: { mine: 1, group: 2 },
        };
        return HttpResponse.json({ result: list });
      }),
      http.post('/api/v1/workflow/task/:id/claim', ({ params }) => {
        claimed.push(String(params.id));
        return HttpResponse.json({ result: {} });
      }),
    );
    renderWithShell('/app/tasks', [{ path: '/app/tasks', element: <TasksPage /> }]);
    expect(await screen.findByRole('link', { name: 'INC0001' })).toHaveAttribute('href', `/app/c_incident/${DOC}`);
    expect(screen.getByLabelText(t('workflow.work.waiting', { n: 2 }))).toHaveTextContent('2');
    expect(screen.getByRole('columnheader', { name: t('workflow.work.col.due') })).toBeInTheDocument();
    expect(screen.getByText(t('workflow.work.overdue'))).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: new RegExp(t('workflow.work.filter.group')) }));
    expect(await screen.findByText('Group task')).toBeInTheDocument();
    expect(location()).toBe('/app/tasks?filter=group');
    fireEvent.click(screen.getByRole('button', { name: t('workflow.work.claim') }));
    await waitFor(() => expect(claimed).toEqual([TASK]));
    expect(filters.slice(0, 2)).toEqual(['mine', 'group']);
  });

  it('작업이 없으면 빈 상태를 보인다', async () => {
    server.use(http.get('/api/v1/workflow/task', () => HttpResponse.json({ result: { tasks: [], counts: { mine: 0, group: 0 } } })));
    renderWithShell('/app/tasks?filter=done', [{ path: '/app/tasks', element: <TasksPage /> }]);
    expect(await screen.findByText(t('workflow.work.empty'))).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: t('workflow.work.filter.done') })).toHaveAttribute('aria-selected', 'true');
  });
});

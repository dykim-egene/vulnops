import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ApprovalDocument, ApprovalItem, RecordApprovals } from '../../api/approval';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { ApprovalLinesPanel } from './ApprovalLinesPanel';
import { ApprovalTab, RequestButton } from './ApprovalTab';
import { DocumentPage } from './DocumentPage';
import { InboxPage } from './InboxPage';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const REQ = '11111111-1111-4111-8111-111111111111';
const APR = '22222222-2222-4222-8222-222222222222';
const DOC = '33333333-3333-4333-8333-333333333333';

const item = (over: Partial<ApprovalItem> = {}): ApprovalItem => ({
  request: REQ,
  approval: APR,
  number: 'APR0001001',
  subject: 'Exception for VUL0001',
  state: 'pending',
  approvalState: 'requested',
  requestedBy: 'Jane',
  requestedOn: '2026-12-09T01:00:00Z',
  tableName: 'x_vuln_item',
  document: DOC,
  overdue: false,
  onBehalfOf: null,
  ...over,
});

const doc = (over: Partial<ApprovalDocument> = {}): ApprovalDocument => ({
  sysId: REQ,
  number: 'APR0001001',
  subject: 'Exception for VUL0001',
  state: 'pending',
  source: 'manual',
  template: 'Exception',
  tableName: 'x_vuln_item',
  document: DOC,
  requestedBy: 'u-req',
  requestedByName: 'Jane',
  requestedOn: '2026-12-09T01:00:00Z',
  decidedOn: null,
  snapshot: { due: { value: '2026-12-31', display_value: '2026-12-31' } },
  lines: [
    {
      sysId: 'l1',
      order: 1,
      kind: 'approve',
      rule: 'one',
      ruleValue: null,
      state: 'pending',
      dueOn: '2026-12-10T01:00:00Z',
      overdueOn: '2026-12-10T01:05:00Z',
      allowFinal: false,
      agreeContinue: false,
      approvers: [
        {
          approval: APR,
          approver: 'u-me',
          approverName: 'Me',
          state: 'requested',
          comments: null,
          decidedOn: null,
          decidedByName: null,
        },
      ],
    },
  ],
  myApproval: APR,
  onBehalfOf: null,
  canFinal: false,
  canWithdraw: false,
  current: { due: { value: '2027-01-31', display_value: '2027-01-31' } },
  recordReadable: true,
  ...over,
});

describe('결재함', () => {
  it('상자를 바꾸면 그 상자의 문서를 보이고 대기 건수와 기한 지남을 표시한다', async () => {
    const boxes: string[] = [];
    server.use(
      http.get('/api/v1/approval/inbox/count', () => HttpResponse.json({ result: { todo: 3 } })),
      http.get('/api/v1/approval/inbox', ({ request }) => {
        const box = new URL(request.url).searchParams.get('box') ?? '';
        boxes.push(box);
        return HttpResponse.json({
          result: { items: box === 'todo' ? [item({ overdue: true })] : [item({ approval: null, subject: 'Mine' })] },
        });
      }),
    );
    renderWithShell('/app/approvals', [{ path: '/app/approvals', element: <InboxPage /> }]);
    const link = await screen.findByRole('link', { name: 'APR0001001' });
    expect(link).toHaveAttribute('href', `/app/approvals/${REQ}`);
    expect(screen.getByText(t('approval.overdue'))).toBeInTheDocument();
    expect(await screen.findByLabelText(t('approval.waiting', { n: 3 }))).toHaveTextContent('3');

    fireEvent.click(screen.getByRole('tab', { name: t('approval.box.requested') }));
    expect(await screen.findByText('Mine')).toBeInTheDocument();
    expect(location()).toBe('/app/approvals?box=requested');
    expect(boxes).toEqual(['todo', 'requested']);
  });

  it('문서가 없으면 빈 상태를 보인다', async () => {
    server.use(http.get('/api/v1/approval/inbox', () => HttpResponse.json({ result: { items: [] } })));
    renderWithShell('/app/approvals?box=cc', [{ path: '/app/approvals', element: <InboxPage /> }]);
    expect(await screen.findByText(t('approval.empty'))).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: t('approval.box.cc') })).toHaveAttribute('aria-selected', 'true');
  });
});

describe('일괄 승인', () => {
  it('고른 문서를 한꺼번에 승인하고 실패한 건은 이유를 보인다', async () => {
    const A2 = '44444444-4444-4444-8444-444444444444';
    let sent: unknown = null;
    server.use(
      http.get('/api/v1/approval/inbox', () =>
        HttpResponse.json({
          result: { items: [item(), item({ request: 'r2', approval: A2, number: 'APR0001002', onBehalfOf: 'Kim' })] },
        }),
      ),
      http.post('/api/v1/approval/bulk_approve', async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({
          result: {
            results: [
              { approval: APR, ok: true, code: null, message: null },
              { approval: A2, ok: false, code: 'APPROVAL_DECIDED', message: 'Already decided' },
            ],
          },
        });
      }),
    );
    renderWithShell('/app/approvals', [{ path: '/app/approvals', element: <InboxPage /> }]);
    expect(await screen.findByText(t('approval.onBehalfOf', { name: 'Kim' }))).toBeInTheDocument();
    const button = screen.getByRole('button', { name: t('approval.bulkApprove', { n: 0 }) });
    expect(button).toBeDisabled();

    fireEvent.click(screen.getByLabelText(t('approval.selectAll')));
    fireEvent.click(screen.getByRole('button', { name: t('approval.bulkApprove', { n: 2 }) }));
    expect(await screen.findByText(t('approval.bulkDone', { ok: 1, failed: 1 }))).toBeInTheDocument();
    expect(sent).toEqual({ approvals: [APR, A2] });
    expect(screen.getByText('APR0001002: Already decided')).toBeInTheDocument();
  });

  it('결재할 문서가 아닌 상자에는 고르는 칸이 없다', async () => {
    server.use(http.get('/api/v1/approval/inbox', () => HttpResponse.json({ result: { items: [item()] } })));
    renderWithShell('/app/approvals?box=done', [{ path: '/app/approvals', element: <InboxPage /> }]);
    await screen.findByRole('link', { name: 'APR0001001' });
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
  });
});

describe('결재 문서', () => {
  const route = [{ path: '/app/approvals/:id', element: <DocumentPage /> }];

  function serve(document: ApprovalDocument) {
    const calls: { url: string; body: unknown }[] = [];
    server.use(
      http.get(`/api/v1/approval/${REQ}`, () => HttpResponse.json({ result: document })),
      http.get('/api/v1/ui/form/:table', () =>
        HttpResponse.json({ result: { fields: { due: { label: 'Due date' } } } }),
      ),
      http.post('/api/v1/approval/:id/:action', async ({ request }) => {
        calls.push({ url: new URL(request.url).pathname, body: await request.text() });
        return new HttpResponse(null, { status: 204 });
      }),
    );
    return calls;
  }

  it('요청 시점 값과 지금 값, 결재선과 기한 지남을 보여 준다', async () => {
    serve(doc());
    renderWithShell(`/app/approvals/${REQ}`, route);
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('APR0001001 Exception for VUL0001');
    const row = await screen.findByRole('row', { name: /Due date/ });
    expect(within(row).getByText('2026-12-31')).toBeInTheDocument();
    expect(within(row).getByText('2027-01-31')).toBeInTheDocument();
    expect(within(row).getByText(t('approval.changed'))).toBeInTheDocument();
    expect(screen.getByText(t('approval.overdue'))).toBeInTheDocument();
    expect(screen.getByRole('link', { name: t('approval.openRecord') })).toHaveAttribute(
      'href',
      `/app/x_vuln_item/${DOC}`,
    );
  });

  it('반려는 의견이 있어야 하고, 승인은 의견 없이 보낸다', async () => {
    const calls = serve(doc());
    renderWithShell(`/app/approvals/${REQ}`, route);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.reject') }));
    expect(await screen.findByText(t('approval.commentRequired'))).toBeInTheDocument();
    expect(calls).toHaveLength(0);

    fireEvent.change(screen.getByLabelText(t('approval.comments')), { target: { value: 'not now' } });
    fireEvent.click(screen.getByRole('button', { name: t('approval.reject') }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: `/api/v1/approval/${APR}/reject`, body: JSON.stringify({ comments: 'not now' }) });

    fireEvent.click(screen.getByRole('button', { name: t('approval.approve') }));
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1]).toEqual({ url: `/api/v1/approval/${APR}/approve`, body: JSON.stringify({ comments: null }) });
  });

  it('전결을 허용한 칸이면 확인 후 전결 승인을 보낸다', async () => {
    const calls = serve(doc({ canFinal: true }));
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    renderWithShell(`/app/approvals/${REQ}`, route);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.finalApprove') }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]?.url).toBe(`/api/v1/approval/${APR}/final_approve`);
  });

  it('전결을 허용하지 않으면 전결 버튼이 없다', async () => {
    serve(doc());
    renderWithShell(`/app/approvals/${REQ}`, route);
    await screen.findByRole('button', { name: t('approval.approve') });
    expect(screen.queryByRole('button', { name: t('approval.finalApprove') })).not.toBeInTheDocument();
  });

  it('합의 칸은 동의·반대로 보이고, 대결이면 원결재자와 대결자를 보인다', async () => {
    const [first] = doc().lines;
    if (!first) throw new Error('fixture has a line');
    const calls = serve(
      doc({
        onBehalfOf: 'Kim',
        lines: [
          { ...first, kind: 'agree', agreeContinue: true },
          {
            ...first,
            sysId: 'l0',
            order: 0,
            kind: 'approve',
            state: 'approved',
            approvers: [
              {
                approval: 'a0',
                approver: 'u-lee',
                approverName: 'Lee',
                state: 'approved',
                comments: null,
                decidedOn: '2026-12-09T02:00:00Z',
                decidedByName: 'Park',
              },
            ],
          },
        ],
      }),
    );
    renderWithShell(`/app/approvals/${REQ}`, route);
    expect(await screen.findByText(t('approval.actingFor', { name: 'Kim' }))).toBeInTheDocument();
    expect(screen.getByText(t('approval.agreeContinue'))).toBeInTheDocument();
    expect(screen.getByText(t('approval.decidedBy', { name: 'Park' }).trim())).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: t('approval.disagree') }));
    expect(await screen.findByText(t('approval.disagreeCommentRequired'))).toBeInTheDocument();
    expect(calls).toHaveLength(0);
    fireEvent.click(screen.getByRole('button', { name: t('approval.agree') }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]?.url).toBe(`/api/v1/approval/${APR}/approve`);
  });

  it('요청자는 확인 후 회수하고, 결정할 것이 없으면 결정 칸이 없다', async () => {
    const calls = serve(doc({ myApproval: null, canWithdraw: true }));
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    renderWithShell(`/app/approvals/${REQ}`, route);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.withdraw') }));
    await waitFor(() => expect(calls.map((c) => c.url)).toEqual([`/api/v1/approval/${REQ}/withdraw`]));
    expect(screen.queryByRole('button', { name: t('approval.approve') })).not.toBeInTheDocument();
  });

  it('볼 수 없는 문서는 없다고만 알린다', async () => {
    server.use(
      http.get(`/api/v1/approval/${REQ}`, () =>
        HttpResponse.json({ status: 404, error: { code: 'NOT_FOUND', message: 'x' } }, { status: 404 }),
      ),
    );
    renderWithShell(`/app/approvals/${REQ}`, route);
    expect(await screen.findByRole('alert')).toHaveTextContent(t('approval.notFound'));
  });
});

describe('업무 폼의 결재', () => {
  const tab: RecordApprovals = {
    templates: [
      { sysId: 't-fixed', name: 'Fixed', description: null, choose: [] },
      { sysId: 't-choose', name: 'Choose', description: 'Pick approvers', choose: [1] },
    ],
    documents: [],
  };

  it('결재 탭은 이 레코드의 문서를 보인다', async () => {
    server.use(
      http.get('/api/v1/approval/record/:table/:id', () =>
        HttpResponse.json({ result: { templates: [], documents: [item({ state: 'approved' })] } }),
      ),
    );
    renderWithShell('/x', [{ path: '/x', element: <ApprovalTab table="x_vuln_item" sysId={DOC} /> }]);
    expect(await screen.findByRole('link', { name: 'APR0001001' })).toBeInTheDocument();
  });

  it('진행 중인 결재가 있으면 요청 버튼 대신 결재 중을 보인다', async () => {
    server.use(
      http.get('/api/v1/approval/record/:table/:id', () =>
        HttpResponse.json({ result: { ...tab, documents: [item()] } }),
      ),
    );
    renderWithShell('/x', [{ path: '/x', element: <RequestButton table="x_vuln_item" sysId={DOC} /> }]);
    expect(await screen.findByRole('link', { name: t('approval.inProgress') })).toHaveAttribute(
      'href',
      `/app/approvals/${REQ}`,
    );
    expect(screen.queryByRole('button', { name: t('approval.request') })).not.toBeInTheDocument();
  });

  it('양식을 골라 요청하고, 결재자를 골라야 하는 양식은 고를 때까지 요청할 수 없다', async () => {
    let sent: unknown = null;
    server.use(
      http.get('/api/v1/approval/record/:table/:id', () => HttpResponse.json({ result: tab })),
      http.get('/api/v1/table/sys_user', () =>
        HttpResponse.json({ result: [{ sys_id: 'u-kim', name: 'Kim' }] }, { headers: { 'X-Total-Count': '1' } }),
      ),
      http.post('/api/v1/approval', async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ result: doc() }, { status: 201 });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: <RequestButton table="x_vuln_item" sysId={DOC} /> }]);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.request') }));
    const dialog = screen.getByRole('dialog');
    fireEvent.change(within(dialog).getByRole('combobox', { name: t('approval.template') }), {
      target: { value: 't-choose' },
    });
    const submit = within(dialog).getByRole('button', { name: t('approval.submit') });
    expect(submit).toBeDisabled();

    const search = within(dialog).getByRole('combobox', {
      name: new RegExp(t('approval.chooseApprovers', { n: 1 })),
    });
    fireEvent.change(search, { target: { value: 'Ki' } });
    fireEvent.mouseDown(await within(dialog).findByRole('option', { name: 'Kim' }));
    expect(within(dialog).getByRole('button', { name: t('approval.removeApprover', { name: 'Kim' }) })).toBeInTheDocument();
    expect(submit).toBeEnabled();

    fireEvent.click(submit);
    await waitFor(() => expect(location()).toBe(`/app/approvals/${REQ}`));
    expect(sent).toEqual({ template: 't-choose', table: 'x_vuln_item', document: DOC, approvers: { 1: ['u-kim'] } });
  });
});

describe('결재선 편집 패널', () => {
  const TPL = '55555555-5555-4555-8555-555555555555';
  const line = (id: string, order: number, over: Record<string, unknown> = {}) => ({
    sys_id: id,
    template: TPL,
    order,
    kind: 'approve',
    approver_type: 'user',
    approvers: 'kim',
    rule: 'one',
    rule_value: null,
    reject_rule: 'any',
    due_hours: null,
    allow_final: false,
    agree_continue: false,
    ...over,
  });

  function serveLines(rows: Record<string, unknown>[]) {
    const writes: { method: string; url: string; body: unknown }[] = [];
    server.use(
      http.get('/api/v1/table/sys_approval_template_line', () =>
        HttpResponse.json({ result: rows }, { headers: { 'X-Total-Count': String(rows.length) } }),
      ),
      http.all('/api/v1/table/sys_approval_template_line*', async ({ request }) => {
        if (request.method === 'GET') return undefined;
        const text = await request.text();
        writes.push({ method: request.method, url: new URL(request.url).pathname, body: text ? JSON.parse(text) : null });
        return HttpResponse.json({ result: {} }, { status: request.method === 'POST' ? 201 : 200 });
      }),
    );
    return writes;
  }

  it('칸을 추가하면 다음 차수로 저장하고, 전결은 결재 칸에서만 고른다', async () => {
    const writes = serveLines([line('l1', 1)]);
    renderWithShell('/x', [{ path: '/x', element: <ApprovalLinesPanel template={TPL} canWrite /> }]);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.lines.add') }));
    const group = screen.getByRole('group', { name: t('approval.order', { n: 2 }) });
    fireEvent.change(within(group).getByLabelText(t('approval.lines.approvers')), { target: { value: 'lee, park' } });
    fireEvent.click(within(group).getByLabelText(t('approval.allowFinal')));
    fireEvent.change(within(group).getByLabelText(t('approval.lines.kind')), { target: { value: 'agree' } });
    expect(within(group).queryByLabelText(t('approval.allowFinal'))).not.toBeInTheDocument();
    fireEvent.click(within(group).getByLabelText(t('approval.agreeContinue')));
    fireEvent.click(within(group.parentElement as HTMLElement).getByRole('button', { name: t('approval.lines.save') }));
    await waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]).toMatchObject({
      method: 'POST',
      body: { template: TPL, order: 2, kind: 'agree', approvers: 'lee, park', allow_final: false, agree_continue: true },
    });
  });

  it('기한을 넣으면 업무 시간표를 고를 수 있다', async () => {
    const writes = serveLines([line('l1', 1)]);
    server.use(http.get('/api/v1/table/sys_work_calendar', () => HttpResponse.json({ result: [{ sys_id: 'cal1', name: 'Weekdays' }] })));
    renderWithShell('/x', [{ path: '/x', element: <ApprovalLinesPanel template={TPL} canWrite /> }]);
    const group = await screen.findByRole('group', { name: t('approval.order', { n: 1 }) });
    expect(within(group).queryByLabelText(t('approval.lines.calendar'))).not.toBeInTheDocument();
    const due = within(group).getByLabelText(t('approval.lines.dueHours'));
    const save = () => fireEvent.click(within(group.parentElement as HTMLElement).getByRole('button', { name: t('approval.lines.save') }));
    fireEvent.change(due, { target: { value: '4' } });
    await within(group).findByRole('option', { name: 'Weekdays' });
    fireEvent.change(within(group).getByLabelText(t('approval.lines.calendar')), { target: { value: 'cal1' } });
    save();
    await waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]?.body).toMatchObject({ due_hours: 4, calendar: 'cal1' });
  });

  it('순서를 바꿀 때는 빈 차수를 거쳐 맞바꾼다', async () => {
    const writes = serveLines([line('l1', 1), line('l2', 2)]);
    renderWithShell('/x', [{ path: '/x', element: <ApprovalLinesPanel template={TPL} canWrite /> }]);
    fireEvent.click(await screen.findByRole('button', { name: t('approval.lines.moveDown', { n: 1 }) }));
    await waitFor(() => expect(writes).toHaveLength(3));
    expect(writes.map((w) => [w.url.split('/').pop(), (w.body as { order: number }).order])).toEqual([
      ['l1', 3],
      ['l2', 1],
      ['l1', 2],
    ]);
  });

  it('쓸 권한이 없으면 읽기만 한다', async () => {
    serveLines([line('l1', 1)]);
    renderWithShell('/x', [{ path: '/x', element: <ApprovalLinesPanel template={TPL} canWrite={false} /> }]);
    const group = await screen.findByRole('group', { name: t('approval.order', { n: 1 }) });
    expect(group).toBeDisabled();
    expect(screen.queryByRole('button', { name: t('approval.lines.add') })).not.toBeInTheDocument();
  });
});

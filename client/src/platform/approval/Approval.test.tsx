import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ApprovalDocument, ApprovalItem, RecordApprovals } from '../../api/approval';
import { t } from '../../shared/i18n';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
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
      approvers: [
        { approval: APR, approver: 'u-me', approverName: 'Me', state: 'requested', comments: null, decidedOn: null },
      ],
    },
  ],
  myApproval: APR,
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

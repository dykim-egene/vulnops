import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ListBundle } from '../../api/ui';
import { server, user } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { ListPage } from '../../app/pages/pages';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const id = (n: number) => `0190a6b2-1c3d-7e4f-8a9b-0000000000${String(n).padStart(2, '0')}`;
const USER = '0190a6b2-0000-7000-8000-00000000000a';

const bundle: ListBundle = {
  table: 'c_task',
  label: '작업',
  view: 'default',
  view_sys_id: 'view-default',
  display_field: 'number',
  columns: [
    { field: 'number', label: '번호', type: 'string', reference: null, sortable: true },
    { field: 'state', label: '상태', type: 'choice', reference: null, sortable: true },
    { field: 'owner', label: '담당자', type: 'reference', reference: 'sys_user', sortable: true },
    { field: 'flag', label: '플래그', type: 'boolean', reference: null, sortable: true },
  ],
  available_fields: [],
  default_order: 'ORDERBYDESCsys_updated_on',
  page_size: 20,
  personalized: false,
  permissions: { create: true, delete: true },
  filter_fields: [
    { field: 'number', label: '번호', type: 'string', choices: null, reference: null, reference_display: null },
    {
      field: 'state',
      label: '상태',
      type: 'choice',
      choices: [
        { value: 'open', label: '열림', inactive: false },
        { value: 'closed', label: '닫힘', inactive: false },
      ],
      reference: null,
      reference_display: null,
    },
    { field: 'owner', label: '담당자', type: 'reference', choices: null, reference: 'sys_user', reference_display: 'user_name' },
    { field: 'flag', label: '플래그', type: 'boolean', choices: null, reference: null, reference_display: null },
  ],
};

const row = (n: number) => ({
  sys_id: { value: id(n), display_value: id(n) },
  number: { value: `TSK${n}`, display_value: `TSK${n}` },
  state: { value: 'open', display_value: '열림' },
  owner: { value: USER, display_value: 'admin', link: '' },
  flag: { value: n % 2 === 0, display_value: String(n % 2 === 0) },
});

let lastQuery: URLSearchParams | null = null;

beforeEach(() => {
  lastQuery = null;
  server.use(
    http.get('/api/v1/ui/list/c_task', () => HttpResponse.json({ result: bundle })),
    http.get('/api/v1/table/c_task', ({ request }) => {
      lastQuery = new URL(request.url).searchParams;
      const limit = Number(lastQuery.get('limit'));
      const offset = Number(lastQuery.get('offset') ?? 0);
      const rows = Array.from({ length: Math.max(0, Math.min(limit, 45 - offset)) }, (_, i) => row(offset + i + 1));
      return HttpResponse.json({ result: rows }, { headers: { 'X-Total-Count': '45' } });
    }),
  );
});

const routes = [{ path: '/app/:table/list', element: <ListPage /> }];

describe('범용 리스트', () => {
  it('번들 컬럼·표시값·링크와 페이지 범위를 표시한다', async () => {
    renderWithShell('/app/c_task/list', routes);
    expect(await screen.findByRole('heading', { name: '작업 리스트' })).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: 'TSK1' })).toHaveAttribute('href', `/app/c_task/${id(1)}`);
    const first = screen.getAllByRole('row')[1] as HTMLElement;
    expect(within(first).getByText('열림')).toBeInTheDocument();
    expect(within(first).getByRole('link', { name: 'admin' })).toHaveAttribute('href', `/app/sys_user/${USER}`);
    expect(within(first).getByText('거짓')).toBeInTheDocument();
    expect(screen.getByText('1-20 / 45')).toBeInTheDocument();
    expect(lastQuery?.get('fields')).toBe('number,state,owner,flag,sys_id');
    expect(lastQuery?.get('query')).toBe('ORDERBYDESCsys_updated_on');
    expect(lastQuery?.get('display_value')).toBe('all');

    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }));
    expect(await screen.findByText('21-40 / 45')).toBeInTheDocument();
    await waitFor(() => expect(lastQuery?.get('offset')).toBe('20'));
  });

  it('현재 단계 컬럼은 조회 필드에서 빼고 화면의 행만 워크플로우 API로 묻는다', async () => {
    const asked: { table: string; ids: string[] }[] = [];
    server.use(
      http.get('/api/v1/ui/list/c_task', () =>
        HttpResponse.json({
          result: {
            ...bundle,
            columns: [...bundle.columns, { field: '$workflow_stage', label: 'Workflow stage', type: 'workflow_stage', reference: null, sortable: false }],
          },
        }),
      ),
      http.post('/api/v1/workflow/stages', async ({ request }) => {
        asked.push((await request.json()) as { table: string; ids: string[] });
        return HttpResponse.json({ result: { stages: { [id(1)]: 'Triage' } } });
      }),
    );
    renderWithShell('/app/c_task/list', routes);
    expect(await screen.findByText('Triage')).toBeInTheDocument();
    expect(screen.getAllByRole('row')[1]).toHaveTextContent('Triage');
    expect(screen.getByRole('columnheader', { name: 'Workflow stage' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Workflow stage/ })).not.toBeInTheDocument();
    expect(lastQuery?.get('fields')).toBe('number,state,owner,flag,sys_id');
    expect(asked[0]?.table).toBe('c_task');
    expect(asked[0]?.ids).toHaveLength(20);
  });

  it('SLA 컬럼은 페이지의 레코드를 한 번에 물어 가장 급한 측정을 보인다', async () => {
    const asked: { table: string; ids: string[] }[] = [];
    server.use(
      http.get('/api/v1/ui/list/c_task', () =>
        HttpResponse.json({
          result: { ...bundle, columns: [...bundle.columns, { field: '$sla', label: 'SLA', type: 'sla', reference: null, sortable: false }] },
        }),
      ),
      http.post('/api/v1/sla/list', async ({ request }) => {
        asked.push((await request.json()) as { table: string; ids: string[] });
        return HttpResponse.json({
          result: { records: { [id(1)]: { name: 'P1', state: 'running', breached: true, remaining_seconds: -7200, percent: 150 } } },
        });
      }),
    );
    renderWithShell('/app/c_task/list', routes);
    expect(await screen.findByText('2시간 초과')).toHaveAttribute('title', 'P1');
    expect(lastQuery?.get('fields')).toBe('number,state,owner,flag,sys_id');
    expect(asked).toHaveLength(1);
    expect(asked[0]?.ids).toHaveLength(20);
  });

  it('머리글 클릭은 오름 → 내림 순환 정렬을 URL에 반영한다', async () => {
    renderWithShell('/app/c_task/list?query=state%3Dopen', routes);
    fireEvent.click(await screen.findByRole('button', { name: '번호 오름차순 정렬' }));
    await waitFor(() => expect(location()).toBe('/app/c_task/list?query=state%3Dopen%5EORDERBYnumber'));
    fireEvent.click(await screen.findByRole('button', { name: '번호 내림차순 정렬' }));
    await waitFor(() => expect(location()).toBe('/app/c_task/list?query=state%3Dopen%5EORDERBYDESCnumber'));
    expect(screen.getByRole('columnheader', { name: /번호/ })).toHaveAttribute('aria-sort', 'descending');
  });

  it('breadcrumb은 클릭한 조건까지 남기고, 전체는 조건만 지운다', async () => {
    renderWithShell(`/app/c_task/list?query=${encodeURIComponent('state=open^flag=true^ORDERBYnumber')}`, routes);
    const crumbs = await screen.findByRole('navigation', { name: '필터' });
    expect(within(crumbs).getByRole('button', { name: '상태 같음 열림' })).toBeInTheDocument();
    fireEvent.click(within(crumbs).getByRole('button', { name: '상태 같음 열림' }));
    await waitFor(() => expect(location()).toBe(`/app/c_task/list?query=${encodeURIComponent('state=open^ORDERBYnumber')}`));
    fireEvent.click(within(screen.getByRole('navigation', { name: '필터' })).getByRole('button', { name: '전체' }));
    await waitFor(() => expect(location()).toBe('/app/c_task/list?query=ORDERBYnumber'));
  });

  it('필터 빌더로 AND/OR 조건을 만들어 실행하면 URL query가 바뀐다', async () => {
    renderWithShell('/app/c_task/list', routes);
    fireEvent.click(await screen.findByRole('button', { name: /조건 편집/ }));
    const builder = screen.getByRole('group', { name: '조건' });
    fireEvent.click(within(builder).getByRole('button', { name: 'AND 조건 추가' }));
    fireEvent.change(within(builder).getByRole('combobox', { name: '필드' }), { target: { value: 'state' } });
    fireEvent.change(within(builder).getByRole('combobox', { name: '값' }), { target: { value: 'closed' } });
    fireEvent.click(within(builder).getByRole('button', { name: 'OR 조건 추가' }));
    const fieldSelects = within(builder).getAllByRole('combobox', { name: '필드' });
    fireEvent.change(fieldSelects[1] as HTMLElement, { target: { value: 'number' } });
    fireEvent.change(within(builder).getAllByRole('combobox', { name: '연산자' })[1] as HTMLElement, { target: { value: 'STARTSWITH' } });
    fireEvent.change(within(builder).getByRole('textbox', { name: '값' }), { target: { value: 'TSK^1' } });
    fireEvent.click(within(builder).getByRole('button', { name: '실행' }));
    await waitFor(() =>
      expect(location()).toBe(`/app/c_task/list?query=${encodeURIComponent('state=closed^ORnumberSTARTSWITHTSK^^1')}`),
    );
    expect(lastQuery?.get('query')).toBe('state=closed^ORnumberSTARTSWITHTSK^^1^ORDERBYDESCsys_updated_on');
  });

  it('선택 삭제는 건별로 실행하고 실패한 건과 사유를 보여 준다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const deleted: string[] = [];
    server.use(
      http.delete('/api/v1/table/c_task/:id', ({ params }) => {
        if (params.id === id(2)) return HttpResponse.json({ status: 403, detail: '권한 없음' }, { status: 403 });
        deleted.push(String(params.id));
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithShell('/app/c_task/list', routes);
    fireEvent.click(await screen.findByRole('checkbox', { name: 'TSK1 선택' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'TSK2 선택' }));
    expect(screen.getByText('선택한 2건:')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '삭제' }));
    expect(await screen.findByText('삭제하지 못한 레코드')).toBeInTheDocument();
    expect(screen.getByText('TSK2: 권한 없음')).toBeInTheDocument();
    expect(deleted).toEqual([id(1)]);
  });

  it('페이지를 넘기면 선택을 비우고, 필드를 고르지 않은 필터 행은 빼고 실행한다', async () => {
    renderWithShell('/app/c_task/list', routes);
    fireEvent.click(await screen.findByRole('checkbox', { name: 'TSK1 선택' }));
    expect(screen.getByText('선택한 1건:')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }));
    await screen.findByRole('link', { name: 'TSK21' });
    expect(screen.queryByText('선택한 1건:')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /조건 편집/ }));
    const builder = screen.getByRole('group', { name: '조건' });
    fireEvent.click(within(builder).getByRole('button', { name: 'AND 조건 추가' }));
    fireEvent.click(within(builder).getByRole('button', { name: '실행' }));
    await waitFor(() => expect(screen.queryByRole('group', { name: '조건' })).not.toBeInTheDocument());
    expect(location()).toBe('/app/c_task/list');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('뷰 기본 정렬이 여러 키면 모두 보낸다', async () => {
    server.use(
      http.get('/api/v1/ui/list/c_task', () => HttpResponse.json({ result: { ...bundle, default_order: 'ORDERBYstate^ORDERBYDESCnumber' } })),
    );
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    expect(lastQuery?.get('query')).toBe('ORDERBYstate^ORDERBYDESCnumber');
  });

  it('페이지 크기를 바꾸면 첫 페이지부터 보여 준다', async () => {
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }));
    expect(await screen.findByText('21-40 / 45')).toBeInTheDocument();
    fireEvent.change(screen.getByRole('combobox', { name: '페이지 크기' }), { target: { value: '50' } });
    expect(await screen.findByText('1-45 / 45')).toBeInTheDocument();
  });

  it('뷰를 찾지 못하면 컬럼 저장이 성공한 것처럼 닫히지 않고 오류를 보여 준다', async () => {
    server.use(http.get('/api/v1/ui/list/c_task', () => HttpResponse.json({ result: { ...bundle, view_sys_id: null } })));
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    fireEvent.click(screen.getByRole('button', { name: /컬럼/ }));
    fireEvent.click(screen.getByRole('button', { name: '저장', hidden: true }));
    expect(await screen.findByText(/뷰를 찾을 수 없어 저장할 수 없습니다/)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: '컬럼 설정', hidden: true })).toBeInTheDocument();
  });

  it('날짜시간 필터는 사용자 TZ로 입력·표시하고 UTC로 조회한다', async () => {
    server.use(
      http.get('/api/v1/auth/me', () =>
        HttpResponse.json({ result: { user: { ...user, sys_id: USER, time_zone: 'Asia/Seoul' }, tenant: 'demo', roles: [] } }),
      ),
      http.get('/api/v1/ui/list/c_task', () =>
        HttpResponse.json({
          result: {
            ...bundle,
            filter_fields: [
              ...bundle.filter_fields,
              { field: 'due', label: '기한', type: 'glide_date_time', choices: null, reference: null, reference_display: null },
            ],
          },
        }),
      ),
    );
    renderWithShell('/app/c_task/list', routes);
    fireEvent.click(await screen.findByRole('button', { name: /조건 편집/ }));
    const builder = screen.getByRole('group', { name: '조건' });
    fireEvent.click(within(builder).getByRole('button', { name: 'AND 조건 추가' }));
    fireEvent.change(within(builder).getByRole('combobox', { name: '필드' }), { target: { value: 'due' } });
    fireEvent.change(within(builder).getByRole('combobox', { name: '연산자' }), { target: { value: '>=' } });
    const input = await within(builder).findByRole('textbox', { name: '값' });
    await waitFor(() => expect(input).toHaveAttribute('placeholder', expect.stringContaining('Asia/Seoul')));
    fireEvent.change(input, { target: { value: '2026-12-02 09:00:00' } });
    fireEvent.click(within(builder).getByRole('button', { name: '실행' }));
    await waitFor(() => expect(new URLSearchParams(location()?.split('?')[1]).get('query')).toBe('due>=2026-12-02T00:00:00Z'));
    const crumbs = screen.getByRole('navigation', { name: '필터' });
    expect(within(crumbs).getByRole('button', { name: /2026-12-02 09:00:00/ })).toBeInTheDocument();
  });

  it('마지막 페이지를 모두 지우면 남은 마지막 페이지로 간다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    server.use(http.delete('/api/v1/table/c_task/:id', () => new HttpResponse(null, { status: 204 })));
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }));
    await screen.findByText('21-40 / 45');
    fireEvent.click(screen.getByRole('button', { name: '다음 페이지' }));
    await screen.findByText('41-45 / 45');
    await screen.findByRole('link', { name: 'TSK41' });
    fireEvent.click(screen.getByRole('checkbox', { name: '모두 선택' }));
    fireEvent.click(screen.getByRole('button', { name: '삭제' }));
    await waitFor(() => expect(lastQuery?.get('offset')).toBe('20'));
  });

  it('필드 타입에 맞지 않는 연산자도 실제 실행될 연산자로 보여 준다', async () => {
    renderWithShell(`/app/c_task/list?query=${encodeURIComponent('ownerLIKEbob')}`, routes);
    fireEvent.click(await screen.findByRole('button', { name: /조건 편집/ }));
    const builder = screen.getByRole('group', { name: '조건' });
    expect(within(builder).getByRole('combobox', { name: '연산자' })).toHaveValue('LIKE');
  });

  it('권한이 없으면 안내, delete 권한이 없으면 선택 상자가 없다', async () => {
    server.use(http.get('/api/v1/ui/list/c_task', () => HttpResponse.json({ result: { ...bundle, permissions: { create: false, delete: false } } })));
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '새로 만들기' })).not.toBeInTheDocument();
  });

  it('번들 403은 "이 테이블을 볼 권한이 없습니다"', async () => {
    server.use(http.get('/api/v1/ui/list/c_task', () => HttpResponse.json({ status: 403 }, { status: 403 })));
    renderWithShell('/app/c_task/list', routes);
    expect(await screen.findByRole('heading', { name: '이 테이블을 볼 권한이 없습니다' })).toBeInTheDocument();
  });

  it('페이지 크기 변경은 개인 설정으로 저장한다', async () => {
    let saved: unknown = null;
    server.use(
      http.get('/api/v1/table/sys_ui_list_user', () => HttpResponse.json({ result: [] }, { headers: { 'X-Total-Count': '0' } })),
      http.post('/api/v1/table/sys_ui_list_user', async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json({ result: { sys_id: 'p1' } }, { status: 201 });
      }),
    );
    renderWithShell('/app/c_task/list', routes);
    await screen.findByRole('link', { name: 'TSK1' });
    fireEvent.change(screen.getByRole('combobox', { name: '페이지 크기' }), { target: { value: '50' } });
    let bundleLoads = 0;
    server.use(
      http.get('/api/v1/ui/list/c_task', () => {
        bundleLoads += 1;
        return HttpResponse.json({ result: bundle });
      }),
    );
    await waitFor(() => expect(saved).toEqual({ table: 'c_task', view: 'view-default', page_size: 50 }));
    // 번들 캐시도 갱신해 곧바로 다시 들어와도 저장한 크기로 열린다
    await waitFor(() => expect(bundleLoads).toBeGreaterThan(0));
    expect(await screen.findByText('1-45 / 45')).toBeInTheDocument();
  });
});

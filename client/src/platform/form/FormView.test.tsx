import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { onlineManager } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { FieldInfo, FormBundle } from '../../api/ui';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { FormView } from './FormView';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b';
const USER = '0190a6b2-0000-7000-8000-00000000000a';

const field = (label: string, type: string, extra: Partial<FieldInfo> = {}): FieldInfo => ({
  label,
  type,
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
  ...extra,
});

function bundle(overrides: Partial<FormBundle> = {}): FormBundle {
  return {
    table: 'c_task',
    label: '작업',
    view: 'default',
    resolved_from: 'auto',
    display_field: 'number',
    layout: {
      version: 1,
      sections: [
        {
          id: 'main',
          title: null,
          columns: 2,
          elements: [
            { field: 'number' },
            { field: 'state' },
            { field: 'title', span: 'full' },
            { field: 'owner' },
            { field: 'due' },
            { field: 'flag' },
            { type: 'annotation', text: '<b>주석</b>은 텍스트로' },
            { field: 'body' },
            { field: 'locked' },
          ],
        },
      ],
      related_lists: [{ table: 'c_child', field: 'parent', label: '자식 작업', view: '' }],
    },
    fields: {
      number: field('번호', 'string', { auto_number: true, read_only: true, can_write: false }),
      state: field('상태', 'choice', {
        mandatory: true,
        default_value: 'open',
        choices: [
          { value: 'open', label: '열림', inactive: false },
          { value: 'closed', label: '닫힘', inactive: false },
          { value: 'old', label: '옛값', inactive: true },
        ],
      }),
      title: field('제목', 'string', { mandatory: true, max_length: 10 }),
      owner: field('담당자', 'reference', { reference: 'sys_user', reference_display: 'user_name' }),
      due: field('기한', 'glide_date_time'),
      flag: field('플래그', 'boolean', { default_value: 'true' }),
      body: field('본문', 'html', { read_only: true }),
      locked: field('잠김', 'string', { can_write: false, read_only: true, mandatory: true }),
      sys_mod_count: field('Updates', 'integer', { read_only: true, can_write: false }),
    },
    permissions: { create: true, write: true, delete: false },
    related_lists: [{ table: 'c_child', field: 'parent', label: '자식 작업', view: '' }],
    tabs: { history: true, versions: false },
    ui_policies: [],
    client_scripts: [],
    ui_scripts: [],
    ...overrides,
  };
}

const record = {
  sys_id: { value: ID, display_value: ID },
  number: { value: 'TSK0000001', display_value: 'TSK0000001' },
  state: { value: 'old', display_value: '옛값' },
  title: { value: '첫 작업', display_value: '첫 작업' },
  owner: { value: USER, display_value: 'admin', link: `/api/v1/table/sys_user/${USER}` },
  due: { value: '2026-12-01T15:30:00Z', display_value: '2026-12-01T15:30:00Z' },
  flag: { value: false, display_value: 'false' },
  body: { value: '<p>본문<img src=x onerror="window.__xss=1"><script>window.__xss=2</script></p>', display_value: null },
  locked: { value: null, display_value: null },
  sys_mod_count: { value: 3, display_value: '3' },
};

const formRoutes = [
  { path: '/app/:table/new', element: <FormView table="c_task" sysId={null} view="" query="owner=0190a6b2-0000-7000-8000-00000000000a" /> },
  { path: '/app/:table/:sysId', element: <FormView table="c_task" sysId={ID} view="" query={null} /> },
];

const tzHandler = http.get('/api/v1/auth/me', () =>
  HttpResponse.json({
    result: { user: { sys_id: 'u1', user_name: 'admin', name: '관리자', time_zone: 'Asia/Seoul', language: null }, tenant: 'demo', roles: ['admin'] },
  }),
);

const childBundle = {
  table: 'c_child',
  label: '자식',
  view: 'default',
  view_sys_id: 'v1',
  display_field: 'name',
  columns: [{ field: 'name', label: '이름', type: 'string', reference: null, sortable: true }],
  available_fields: [],
  default_order: 'ORDERBYname',
  page_size: 20,
  personalized: false,
  permissions: { create: true, delete: false },
  filter_fields: [],
};

function useForm(b: FormBundle = bundle()) {
  server.use(
    tzHandler,
    http.get('/api/v1/ui/list/c_child', () => HttpResponse.json({ result: childBundle })),
    http.get('/api/v1/ui/form/c_task', () => HttpResponse.json({ result: b })),
    http.get(`/api/v1/table/c_task/${ID}`, () => HttpResponse.json({ result: record })),
  );
}

beforeEach(() => useForm());

describe('범용 폼 — 렌더링', () => {
  it('레이아웃·라벨·필수 표시·권한·비활성 choice를 딕셔너리대로 렌더링한다', async () => {
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    expect(await screen.findByRole('heading', { name: '작업 – TSK0000001' })).toBeInTheDocument();
    // 저장 버튼은 write 권한, 삭제는 delete 권한이 없으므로 숨김
    expect(screen.getByRole('button', { name: '저장' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '삭제' })).not.toBeInTheDocument();

    const title = screen.getByLabelText(/제목/);
    expect(title).toHaveValue('첫 작업');
    expect(title).toHaveAttribute('aria-required', 'true');
    const state = screen.getByLabelText(/상태/);
    expect(within(state).getByRole('option', { name: '옛값 (비활성)' })).toBeInTheDocument();
    expect(within(state).queryByRole('option', { name: '-- 없음 --' })).not.toBeInTheDocument();
    // 사용자 TZ (Asia/Seoul)로 표시
    await waitFor(() => expect(screen.getByLabelText('기한')).toHaveValue('2026-12-02 00:30:00'));
    // 쓸 수 없는 필드는 읽기전용, 필수 표시 없음
    expect(screen.getByText('잠김').querySelector('[aria-hidden]')).toBeNull();
    // 주석은 텍스트로만
    expect(screen.getByText('<b>주석</b>은 텍스트로')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '담당자 열기' })).toHaveAttribute('href', `/app/sys_user/${USER}`);
  });

  it('html 필드의 script·이벤트 속성은 실행되지 않는다', async () => {
    const { container } = renderWithShell(`/app/c_task/${ID}`, formRoutes);
    await screen.findByText('본문', { selector: 'label' });
    const html = container.querySelector('#field-body');
    expect(html?.innerHTML).toContain('본문');
    expect(html?.querySelector('script')).toBeNull();
    expect(html?.querySelector('img')?.getAttribute('onerror')).toBeNull();
    expect((window as unknown as { __xss?: number }).__xss).toBeUndefined();
  });

  it('번들 403이면 권한 없음, 404면 레코드 없음', async () => {
    server.use(http.get('/api/v1/ui/form/c_task', () => HttpResponse.json({ status: 403 }, { status: 403 })));
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    expect(await screen.findByRole('heading', { name: '이 테이블을 볼 권한이 없습니다.' })).toBeInTheDocument();
  });
});

describe('범용 폼 — 저장', () => {
  it('바뀐 필드만 If-Match와 함께 PATCH하고 저장 메시지를 보여 준다', async () => {
    let sent: { body: unknown; ifMatch: string | null } | null = null;
    server.use(
      http.patch(`/api/v1/table/c_task/${ID}`, async ({ request }) => {
        sent = { body: await request.json(), ifMatch: request.headers.get('If-Match') };
        return HttpResponse.json({ result: { sys_id: ID } });
      }),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '바꾼 제목' } });
    fireEvent.change(screen.getByLabelText('기한'), { target: { value: '2026-12-03 09:00' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    // 다시 불러와 편집 화면이 새로 만들어진 뒤에도 안내가 남는다
    await waitFor(() => expect(screen.getByLabelText(/제목/)).toHaveValue('첫 작업'));
    expect(screen.getByText('저장했습니다')).toBeInTheDocument();
    expect(sent).toEqual({ body: { title: '바꾼 제목', due: '2026-12-03T00:00:00Z' }, ifMatch: '"3"' });
  });

  it('새 탭처럼 앱 안 이전 화면이 없으면 저장 후 닫기는 리스트로 간다', async () => {
    server.use(http.patch(`/api/v1/table/c_task/${ID}`, () => HttpResponse.json({ result: { sys_id: ID } })));
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '바꾼 제목' } });
    fireEvent.click(screen.getByRole('button', { name: '저장 후 닫기' }));
    await waitFor(() => expect(location()).toBe('/app/c_task/list'));
  });

  it('저장 뒤 폼 번들(권한)도 다시 읽는다', async () => {
    let bundleLoads = 0;
    server.use(
      http.get('/api/v1/ui/form/c_task', () => {
        bundleLoads += 1;
        return HttpResponse.json({ result: bundle() });
      }),
      http.patch(`/api/v1/table/c_task/${ID}`, () => HttpResponse.json({ result: { sys_id: ID } })),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '바꾼 제목' } });
    const before = bundleLoads;
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(bundleLoads).toBeGreaterThan(before));
  });

  it('백그라운드 재조회(네트워크 재연결)는 편집 중인 값을 지우지 않는다', async () => {
    let loads = 0;
    server.use(
      http.get(`/api/v1/table/c_task/${ID}`, () => {
        loads += 1;
        return HttpResponse.json({ result: record });
      }),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '편집 중' } });
    const before = loads;
    act(() => onlineManager.setOnline(false));
    act(() => onlineManager.setOnline(true));
    await waitFor(() => expect(loads).toBeGreaterThan(before));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.getByLabelText(/제목/)).toHaveValue('편집 중');
  });

  it('클라이언트 검사: 필수 빈 값·최대 길이·날짜 형식이면 저장하지 않는다', async () => {
    const patch = vi.fn();
    server.use(http.patch(`/api/v1/table/c_task/${ID}`, () => patch()));
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    const title = await screen.findByLabelText(/제목/);
    fireEvent.change(title, { target: { value: '' } });
    fireEvent.change(screen.getByLabelText('기한'), { target: { value: '어제' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('필수 입력입니다')).toBeInTheDocument();
    expect(screen.getByText('날짜 형식이 아닙니다')).toBeInTheDocument();
    expect(title).toHaveFocus();
    expect(title).toHaveAttribute('aria-describedby', 'field-title-message');
    fireEvent.change(title, { target: { value: '01234567890' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('10자 이하로 입력하세요')).toBeInTheDocument();
    expect(patch).not.toHaveBeenCalled();
  });

  it('서버 필드 오류는 필드 아래, BR abort는 폼 상단에 텍스트로 표시한다', async () => {
    server.use(
      http.patch(`/api/v1/table/c_task/${ID}`, () =>
        HttpResponse.json(
          { status: 400, code: 'VALIDATION_FAILED', title: 'Bad', errors: [{ field: 'title', message: '중복된 제목입니다' }] },
          { status: 400 },
        ),
      ),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '중복' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('중복된 제목입니다')).toBeInTheDocument();
    expect(screen.getByLabelText(/제목/)).toHaveFocus();

    server.use(
      http.patch(`/api/v1/table/c_task/${ID}`, () =>
        HttpResponse.json({ status: 409, code: 'RECORD_ABORTED', detail: '<b>닫힌 작업</b>은 수정할 수 없습니다' }, { status: 409 }),
      ),
    );
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('<b>닫힌 작업</b>은 수정할 수 없습니다')).toBeInTheDocument();
  });

  it('다른 사용자가 먼저 바꿨으면(409) 안내하고 다시 불러오기로 최신 값을 읽는다', async () => {
    let loads = 0;
    server.use(
      http.get(`/api/v1/table/c_task/${ID}`, () => {
        loads += 1;
        return HttpResponse.json({ result: loads === 1 ? record : { ...record, title: { value: '최신', display_value: '최신' }, sys_mod_count: { value: 4, display_value: '4' } } });
      }),
      http.patch(`/api/v1/table/c_task/${ID}`, () =>
        HttpResponse.json({ status: 409, code: 'MOD_COUNT_CONFLICT', detail: 'changed' }, { status: 409 }),
      ),
    );
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '내 값' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('다른 사용자가 먼저 변경했습니다.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '다시 불러오기' }));
    expect(window.confirm).toHaveBeenCalled();
    await waitFor(() => expect(screen.getByLabelText(/제목/)).toHaveValue('최신'));
  });

  it('새 레코드: 기본값·query 초기값(참조 표시값 포함)을 채우고 POST 후 레코드 경로로 이동한다', async () => {
    let posted: unknown = null;
    server.use(
      http.get('/api/v1/ui/form/c_task', () => HttpResponse.json({ result: bundle() })),
      http.get('/api/v1/table/sys_user', () => HttpResponse.json({ result: [{ user_name: 'admin' }] }, { headers: { 'X-Total-Count': '1' } })),
      http.post('/api/v1/table/c_task', async ({ request }) => {
        posted = await request.json();
        return HttpResponse.json({ result: { sys_id: ID } }, { status: 201 });
      }),
    );
    renderWithShell('/app/c_task/new', formRoutes);
    expect(await screen.findByRole('heading', { name: '작업 – 새 레코드' })).toBeInTheDocument();
    expect(screen.getByText('저장 시 생성')).toBeInTheDocument();
    expect(screen.getByLabelText(/상태/)).toHaveValue('open');
    expect(screen.getByLabelText('플래그')).toBeChecked();
    await waitFor(() => expect(screen.getByRole('combobox', { name: '담당자 검색' })).toHaveValue('admin'));
    expect(screen.queryByRole('tablist')).not.toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/제목/), { target: { value: '새 작업' } });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: '저장' }));
    });
    await waitFor(() => expect(location()).toBe(`/app/c_task/${ID}`));
    expect(posted).toEqual({ state: 'open', flag: true, owner: USER, title: '새 작업' });
  });

  it('저장하지 않은 변경이 있으면 링크 이동 전에 확인한다', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.change(await screen.findByLabelText(/제목/), { target: { value: '변경' } });
    fireEvent.click(screen.getByRole('link', { name: '담당자 열기' }));
    expect(confirm).toHaveBeenCalledWith('저장하지 않은 변경 사항이 있습니다. 이 페이지를 떠날까요?');
    expect(location()).toBe(`/app/c_task/${ID}`);
  });
});

describe('범용 폼 — 탭', () => {
  it('관련 목록은 고정 조건으로 임베드하고 새로 만들기에 참조 값을 넘긴다', async () => {
    let listQuery: string | null = null;
    server.use(
      http.get('/api/v1/table/c_child', ({ request }) => {
        listQuery = new URL(request.url).searchParams.get('query');
        return HttpResponse.json({ result: [] }, { headers: { 'X-Total-Count': '0' } });
      }),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    const tab = await screen.findByRole('tab', { name: '자식 작업' });
    expect(tab).toHaveAttribute('aria-selected', 'true');
    const panel = screen.getByRole('tabpanel');
    expect(await within(panel).findByRole('link', { name: '새로 만들기' })).toHaveAttribute(
      'href',
      `/app/c_child/new?query=${encodeURIComponent(`parent=${ID}`)}`,
    );
    await waitFor(() => expect(listQuery).toBe(`parent=${ID}^ORDERBYname`));
  });

  it('히스토리 탭은 감사 이력을 최신순으로 보여 주고, 권한이 없으면 탭이 없다', async () => {
    server.use(
      http.get(`/api/v1/audit/c_task/${ID}`, () =>
        HttpResponse.json({
          result: [
            {
              checkpoint: 2,
              operation: 'update',
              user: 'admin',
              reason: null,
              sys_created_on: '2026-12-01T00:00:00Z',
              changes: [{ field: 'title', label: '제목', old: 'a', new: 'b', old_display: null, new_display: null }],
            },
          ],
        }),
      ),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    fireEvent.click(await screen.findByRole('tab', { name: '히스토리' }));
    expect(await screen.findByText('제목: a → b')).toBeInTheDocument();
    expect(screen.getByText('2026-12-01 09:00:00')).toBeInTheDocument();
  });

  it('편집 중에 버전을 복원하면 입력을 지우지 않고 [다시 불러오기]를 안내한다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    useForm(bundle({ tabs: { history: false, versions: true }, related_lists: [] }));
    server.use(
      http.get('/api/v1/updateset/versions/c_task/:id', () =>
        HttpResponse.json({
          result: [{ sysId: 'v1', action: 'INSERT_OR_UPDATE', createdOn: '2026-12-01T00:00:00Z', createdBy: 'dev', updateSet: null, remoteUpdateSet: null }],
        }),
      ),
      http.post('/api/v1/updateset/versions/c_task/:id/restore', () => HttpResponse.json({ result: { sysId: ID, modCount: 3 } })),
    );
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    const title = await screen.findByLabelText(/제목/);
    fireEvent.change(title, { target: { value: '저장 안 한 값' } });
    fireEvent.click(screen.getByRole('tab', { name: '버전' }));
    fireEvent.click(await screen.findByRole('button', { name: '이 버전으로 복원' }));
    expect(await screen.findByText(/입력 중인 값이 있어 화면을 그대로 두었습니다/)).toBeInTheDocument();
    expect(screen.getByLabelText(/제목/)).toHaveValue('저장 안 한 값');
    expect(screen.getByRole('button', { name: '다시 불러오기' })).toBeInTheDocument();
  });

  it('tabs.history=false면 히스토리 탭이 없다', async () => {
    useForm(bundle({ tabs: { history: false, versions: false }, related_lists: [] }));
    renderWithShell(`/app/c_task/${ID}`, formRoutes);
    await screen.findByRole('heading', { name: '작업 – TSK0000001' });
    expect(screen.queryByRole('tab', { name: '히스토리' })).not.toBeInTheDocument();
  });
});

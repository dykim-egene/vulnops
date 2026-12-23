import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import type { FormDefinition, MyRequest, PortalHome as Home, RequestDetail } from '../../api/portal';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { FormListPage } from './FormListPage';
import { MyRequestsPage } from './MyRequestsPage';
import { PortalHome } from './PortalHome';
import { RequestDetailPage } from './RequestDetailPage';
import { RequestFormPage } from './RequestFormPage';

const REQ_ID = '01900000-0000-7000-8000-000000000001';

const request = (fields: Partial<MyRequest> = {}): MyRequest => ({
  table: 'u_ticket',
  sys_id: REQ_ID,
  number: 'TKT0001',
  title: '장비 신청',
  state: 'new',
  state_display: '새로 만듦',
  closed: false,
  created_on: '2026-12-01 01:00:00',
  updated_on: '2026-12-02 01:00:00',
  ...fields,
});

const home: Home = {
  links: [
    { title: '사내 공지', description: '공지 모음', url: '/p/notice' },
    { title: '위험 링크', description: null, url: 'javascript:alert(1)' },
  ],
  categories: [{ sys_id: 'c1', title: '하드웨어', description: '장비 요청', icon: null, form_count: 2 }],
  uncategorized: 1,
  requests: [request()],
};

const definition: FormDefinition = {
  form_id: 'equipment',
  title: '장비 신청',
  description: '필요한 장비를 적어 주세요.',
  category: 'c1',
  questions: [
    { name: 'intro', label: '안내', help: '승인까지 2일 걸립니다.', type: 'label', mandatory: false, default_value: null, choices: null, reference_table: null, max_length: null, reference_display: null, default_display: null },
    { name: 'summary', label: '요약', help: '한 줄로', type: 'string', mandatory: true, default_value: null, choices: null, reference_table: null, max_length: 20, reference_display: null, default_display: null },
    {
      name: 'urgency',
      label: '긴급도',
      help: null,
      type: 'choice',
      mandatory: false,
      default_value: '2',
      choices: [
        { value: '1', label: '높음' },
        { value: '2', label: '낮음' },
      ],
      reference_table: null,
      max_length: null,
      reference_display: null,
      default_display: null,
    },
    { name: 'mail', label: '연락처', help: null, type: 'email', mandatory: false, default_value: null, choices: null, reference_table: null, max_length: 255, reference_display: null, default_display: null },
    { name: 'who', label: '사용자', help: null, type: 'reference', mandatory: false, default_value: 'u1', choices: null, reference_table: 'sys_user', max_length: null, reference_display: 'user_name', default_display: 'admin' },
  ],
};

const detail: RequestDetail = {
  form: {
    table: 'u_ticket',
    label: '티켓',
    view: 'default',
    resolved_from: 'default',
    display_field: 'number',
    layout: { version: 1, sections: [{ id: 's1', title: null, columns: 1, elements: [{ field: 'short_description' }, { field: 'opened_by' }] }] },
    fields: {
      short_description: { label: '요약', type: 'string', mandatory: true, read_only: true, max_length: 160, choices: null, reference: null, reference_display: null, attributes: {}, default_value: null, auto_number: false, can_read: true, can_write: false },
      opened_by: { label: '요청자', type: 'reference', mandatory: false, read_only: true, max_length: null, choices: null, reference: 'sys_user', reference_display: 'user_name', attributes: {}, default_value: null, auto_number: false, can_read: true, can_write: false },
    },
    permissions: { create: false, write: false, delete: false },
    related_lists: [],
    tabs: { history: false, versions: false, workflow: false },
    ui_policies: [],
    client_scripts: [],
    ui_scripts: [],
  },
  record: {
    short_description: { value: '모니터', display_value: '모니터' },
    opened_by: { value: 'u1', display_value: 'admin' },
  },
  summary: request(),
};

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

describe('포털 홈', () => {
  it('배너·바로가기·분류·최근 요청을 보여 주고 내부 경로가 아닌 바로가기는 그리지 않는다', async () => {
    server.use(
      http.get('/api/v1/public/branding', () =>
        HttpResponse.json({ result: { title: 'A사', message: '무엇이든 요청하세요.\n<b>굵게</b>', footer: null, accent_color: null, background: 'gradient', background_color: null, layout: 'center' } }),
      ),
      http.get('/api/v1/portal/home', () => HttpResponse.json({ result: home })),
    );
    renderWithShell('/portal', [{ path: '/portal', element: <PortalHome /> }]);
    expect(await screen.findByRole('heading', { name: 'A사' })).toBeInTheDocument();
    // 안내 문구는 일반 텍스트
    expect(screen.getByTestId('portal-message')).toHaveTextContent('<b>굵게</b>');
    expect(await screen.findByRole('link', { name: /사내 공지/ })).toHaveAttribute('href', '/p/notice');
    expect(screen.queryByRole('link', { name: /위험 링크/ })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: /하드웨어/ })).toHaveAttribute('href', '/portal/forms?category=c1');
    expect(screen.getByRole('link', { name: /기타 요청/ })).toHaveAttribute('href', '/portal/forms?category=none');
    expect(screen.getByRole('link', { name: 'TKT0001' })).toHaveAttribute('href', `/portal/requests/u_ticket/${REQ_ID}`);
    await waitFor(() => expect(document.title).toBe('홈 | A사'));
  });

  it('브랜딩이 없으면 기본 문구, 요청이 없으면 빈 안내', async () => {
    server.use(http.get('/api/v1/portal/home', () => HttpResponse.json({ result: { links: [], categories: [], uncategorized: 0, requests: [] } })));
    renderWithShell('/portal', [{ path: '/portal', element: <PortalHome /> }]);
    expect(await screen.findByRole('heading', { name: '무엇을 도와드릴까요?' })).toBeInTheDocument();
    expect(await screen.findByText('사용할 수 있는 요청 양식이 없습니다.')).toBeInTheDocument();
    expect(screen.getByText('요청이 없습니다.')).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('홈 | demo'));
  });
});

describe('요청 양식 목록', () => {
  it('분류 이름을 제목으로 쓰고 양식으로 링크한다', async () => {
    let category: string | null = null;
    server.use(
      http.get('/api/v1/portal/home', () => HttpResponse.json({ result: home })),
      http.get('/api/v1/portal/forms', ({ request: r }) => {
        category = new URL(r.url).searchParams.get('category');
        return HttpResponse.json({ result: [{ form_id: 'equipment', title: '장비 신청', description: null, category: 'c1' }] });
      }),
    );
    renderWithShell('/portal/forms?category=c1', [{ path: '/portal/forms', element: <FormListPage /> }]);
    expect(await screen.findByRole('heading', { name: '하드웨어' })).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: /장비 신청/ })).toHaveAttribute('href', '/portal/forms/equipment');
    expect(category).toBe('c1');
  });
});

describe('요청 양식 작성', () => {
  const renderForm = () => renderWithShell('/portal/forms/equipment', [{ path: '/portal/forms/:formId', element: <RequestFormPage /> }]);

  it('질문을 같은 타입의 입력으로 그리고, 필수·형식을 먼저 검사한 뒤 답만 제출한다', async () => {
    let body: unknown = null;
    server.use(
      http.get('/api/v1/portal/forms/equipment', () => HttpResponse.json({ result: definition })),
      http.post('/api/v1/portal/forms/equipment/submit', async ({ request: r }) => {
        body = await r.json();
        return HttpResponse.json({ result: { table: 'u_ticket', sys_id: REQ_ID, number: 'TKT0002', message: null } });
      }),
    );
    renderForm();
    expect(await screen.findByRole('heading', { name: '장비 신청' })).toBeInTheDocument();
    expect(screen.getByText(/승인까지 2일 걸립니다/)).toBeInTheDocument();
    expect(screen.getByText('한 줄로')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: '긴급도' })).toHaveValue('2');
    // 참조 기본값은 표시 값으로, 포털에서는 앱 셸로 여는 링크가 없다
    expect(screen.getByRole('combobox', { name: '사용자 검색' })).toHaveValue('admin');
    expect(screen.queryByRole('link', { name: /사용자/ })).not.toBeInTheDocument();

    fireEvent.change(screen.getByRole('textbox', { name: '연락처' }), { target: { value: 'not-mail' } });
    fireEvent.click(screen.getByRole('button', { name: '제출' }));
    expect(await screen.findByText('표시된 답을 확인하세요.')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: /요약/ })).toHaveAttribute('aria-invalid', 'true');
    expect(body).toBeNull();

    fireEvent.change(screen.getByRole('textbox', { name: /요약/ }), { target: { value: '모니터' } });
    fireEvent.change(screen.getByRole('textbox', { name: '연락처' }), { target: { value: 'a@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '제출' }));
    expect(await screen.findByText('요청 TKT0002을(를) 제출했습니다.')).toBeInTheDocument();
    expect(body).toEqual({ answers: { summary: '모니터', urgency: '2', mail: 'a@example.com', who: 'u1' } });
    expect(screen.getByRole('link', { name: '요청 보기' })).toHaveAttribute('href', `/portal/requests/u_ticket/${REQ_ID}`);
  });

  it('서버 오류는 질문 옆과 위에 보인다', async () => {
    server.use(
      http.get('/api/v1/portal/forms/equipment', () => HttpResponse.json({ result: definition })),
      http.post('/api/v1/portal/forms/equipment/submit', () =>
        HttpResponse.json(
          { status: 400, code: 'VALIDATION_FAILED', detail: 'Validation failed', errors: [{ field: 'summary', message: '이미 있는 요약입니다' }, { field: 'x', message: '스크립트 오류' }] },
          { status: 400 },
        ),
      ),
    );
    renderForm();
    fireEvent.change(await screen.findByRole('textbox', { name: /요약/ }), { target: { value: '모니터' } });
    fireEvent.click(screen.getByRole('button', { name: '제출' }));
    expect(await screen.findByText('이미 있는 요약입니다')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('스크립트 오류');
  });

  it('제출 스크립트가 거부하면 메시지를 보이고 다시 제출할 수 있다', async () => {
    server.use(
      http.get('/api/v1/portal/forms/equipment', () => HttpResponse.json({ result: definition })),
      http.post('/api/v1/portal/forms/equipment/submit', () => HttpResponse.json({ status: 409, code: 'RECORD_ABORTED', detail: '근무 시간에만 요청할 수 있습니다' }, { status: 409 })),
    );
    renderForm();
    fireEvent.change(await screen.findByRole('textbox', { name: /요약/ }), { target: { value: '모니터' } });
    fireEvent.click(screen.getByRole('button', { name: '제출' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('근무 시간에만 요청할 수 있습니다');
    expect(screen.getByRole('button', { name: '제출' })).toBeEnabled();
  });

  it('보이지 않는 양식은 없는 양식으로 안내한다', async () => {
    server.use(http.get('/api/v1/portal/forms/equipment', () => HttpResponse.json({ status: 404, code: 'FORM_NOT_FOUND' }, { status: 404 })));
    renderForm();
    expect(await screen.findByRole('alert')).toHaveTextContent('없거나 사용할 수 없는 요청 양식입니다.');
  });
});

describe('내 요청', () => {
  it('상태 필터와 페이징을 URL로 바꾼다', async () => {
    const calls: string[] = [];
    server.use(
      http.get('/api/v1/portal/requests', ({ request: r }) => {
        calls.push(new URL(r.url).search);
        return HttpResponse.json({ result: { rows: [request({ closed: true, state_display: '완료됨' })], total_count: 45 } });
      }),
    );
    renderWithShell('/portal/requests', [{ path: '/portal/requests', element: <MyRequestsPage /> }]);
    expect(await screen.findByText('완료됨')).toBeInTheDocument();
    expect(screen.getByText('45건 중 1–20')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '다음' }));
    await waitFor(() => expect(location()).toBe('/portal/requests?offset=20'));
    fireEvent.click(within(screen.getByRole('group', { name: '요청 상태' })).getByRole('button', { name: '완료' }));
    await waitFor(() => expect(location()).toBe('/portal/requests?state=closed'));
    await waitFor(() => expect(calls).toContain('?offset=0&limit=20&state=closed'));
    expect(calls[0]).toBe('?offset=0&limit=20');
  });
});

describe('요청 한 건 보기', () => {
  it('폼 레이아웃을 읽기 전용으로 그린다', async () => {
    server.use(http.get(`/api/v1/portal/requests/u_ticket/${REQ_ID}`, () => HttpResponse.json({ result: detail })));
    renderWithShell(`/portal/requests/u_ticket/${REQ_ID}`, [{ path: '/portal/requests/:table/:sysId', element: <RequestDetailPage /> }]);
    expect(await screen.findByRole('heading', { name: '장비 신청 – TKT0001' })).toBeInTheDocument();
    expect(screen.getByText('새로 만듦')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: /요약/ })).toHaveAttribute('readonly');
    expect(screen.getByText('admin')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /저장/ })).not.toBeInTheDocument();
  });

  it('내 요청이 아니면 없는 요청으로 안내한다', async () => {
    server.use(http.get(`/api/v1/portal/requests/u_ticket/${REQ_ID}`, () => HttpResponse.json({ status: 404, code: 'REQUEST_NOT_FOUND' }, { status: 404 })));
    renderWithShell(`/portal/requests/u_ticket/${REQ_ID}`, [{ path: '/portal/requests/:table/:sysId', element: <RequestDetailPage /> }]);
    expect(await screen.findByRole('alert')).toHaveTextContent('없거나 볼 수 없는 요청입니다.');
  });
});

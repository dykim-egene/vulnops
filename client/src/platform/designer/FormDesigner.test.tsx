import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { FieldInfo, FormBundle, FormLayout } from '../../api/ui';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { FormDesignerPage } from './FormDesigner';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const field = (label: string): FieldInfo => ({
  label,
  type: 'string',
  mandatory: false,
  read_only: false,
  max_length: 100,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
});

const autoLayout: FormLayout = {
  version: 1,
  sections: [{ id: 'main', title: null, columns: 2, elements: [{ field: 'a' }, { field: 'b' }] }],
  related_lists: [],
};

function bundle(overrides: Partial<FormBundle> = {}): FormBundle {
  return {
    table: 'c_task',
    label: '작업',
    view: 'default',
    resolved_from: 'auto',
    display_field: null,
    layout: autoLayout,
    fields: { a: field('가'), b: field('나'), c: field('다'), d: field('라') },
    permissions: { create: true, write: true, delete: true },
    related_lists: [],
    tabs: { history: false, versions: false },
    ui_policies: [],
    client_scripts: [],
    ui_scripts: [],
    ...overrides,
  };
}

const routes = [{ path: '/app/form-designer', element: <FormDesignerPage /> }];

interface Calls {
  posted: unknown[];
  patched: { body: unknown; ifMatch: string | null }[];
}

function setup({ b = bundle(), own = null as null | { layout: FormLayout; mod: number }, patchStatus = 200 } = {}): Calls {
  const calls: Calls = { posted: [], patched: [] };
  server.use(
    http.get('/api/v1/ui/form/c_task', ({ request }) => {
      // 번역문이 원문으로 저장되지 않도록 항상 원문 레이아웃을 요청한다 (P-19)
      expect(new URL(request.url).searchParams.get('source_layout')).toBe('true');
      return HttpResponse.json({ result: b });
    }),
    http.get('/api/v1/table/sys_ui_view', ({ request }) => {
      expect(new URL(request.url).searchParams.get('query')).toBe('name=default');
      return HttpResponse.json({ result: [{ sys_id: 'view-1' }] }, { headers: { 'X-Total-Count': '1' } });
    }),
    http.get('/api/v1/table/sys_ui_form', ({ request }) => {
      expect(new URL(request.url).searchParams.get('query')).toBe('table=c_task^view=view-1');
      const rows = own ? [{ sys_id: 'form-1', sys_mod_count: own.mod, layout: own.layout }] : [];
      return HttpResponse.json({ result: rows }, { headers: { 'X-Total-Count': String(rows.length) } });
    }),
    http.post('/api/v1/table/sys_ui_form', async ({ request }) => {
      calls.posted.push(await request.json());
      return HttpResponse.json({ result: { sys_id: 'form-1' } }, { status: 201 });
    }),
    http.patch('/api/v1/table/sys_ui_form/form-1', async ({ request }) => {
      calls.patched.push({ body: await request.json(), ifMatch: request.headers.get('If-Match') });
      if (patchStatus === 409) {
        return HttpResponse.json({ status: 409, code: 'MOD_COUNT_CONFLICT', detail: 'conflict' }, { status: 409 });
      }
      if (patchStatus === 400) {
        return HttpResponse.json(
          { status: 400, code: 'VALIDATION_FAILED', detail: 'invalid', errors: [{ field: 'layout', message: 'sections[0].elements[0]: 서버 오류' }] },
          { status: 400 },
        );
      }
      return HttpResponse.json({ result: { sys_id: 'form-1' } });
    }),
  );
  return calls;
}

const elementFields = (body: unknown, section = 0) =>
  ((body as { layout: FormLayout }).layout.sections[section]?.elements ?? []).map((el) => ('field' in el ? el.field : el.type));

describe('폼 디자이너', () => {
  it('자동 레이아웃에서 시작해 키보드(버튼)만으로 필드 추가·이동 후 새 sys_ui_form으로 저장한다', async () => {
    const calls = setup();
    renderWithShell('/app/form-designer?table=c_task', routes);
    expect(await screen.findByText(/자동 레이아웃으로 시작합니다/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '저장' })).toBeDisabled();

    // 팔레트: 배치하지 않은 필드만
    const palette = screen.getByRole('complementary', { name: '필드' });
    expect(within(palette).queryByText('가')).not.toBeInTheDocument();
    fireEvent.click(within(palette).getByRole('button', { name: '라 추가' }));
    expect(within(palette).queryByRole('button', { name: '라 추가' })).not.toBeInTheDocument();

    // 섹션 추가 → 요소 선택 → 다음 섹션으로, 위로
    fireEvent.click(screen.getByRole('button', { name: '섹션 추가' }));
    fireEvent.click(screen.getByRole('button', { name: /^가/, pressed: false }));
    const tools = screen.getByRole('group', { name: '가 이동' });
    fireEvent.click(within(tools).getByRole('button', { name: '아래로' }));
    fireEvent.click(within(tools).getByRole('button', { name: '다음 섹션으로' }));
    fireEvent.click(screen.getByRole('button', { name: '섹션 2 위로' }));

    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(calls.posted).toHaveLength(1));
    const body = calls.posted[0] as { table: string; view: string; active: boolean; layout: FormLayout };
    expect(body).toMatchObject({ table: 'c_task', view: 'view-1', active: true });
    expect(body.layout.sections.map((s) => s.id)).toEqual(['section_2', 'main']);
    expect(elementFields(body, 0)).toEqual(['a']);
    expect(elementFields(body, 1)).toEqual(['b', 'd']);
    expect(await screen.findByText('레이아웃을 저장했습니다')).toBeInTheDocument();
  });

  it('저장된 레이아웃은 If-Match로 수정하고, 409면 다른 사용자 변경 안내와 다시 불러오기를 보여 준다', async () => {
    const calls = setup({ own: { layout: autoLayout, mod: 4 }, patchStatus: 409 });
    renderWithShell('/app/form-designer?table=c_task', routes);
    fireEvent.click(await screen.findByRole('button', { name: '다 추가' }));
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText(/다른 사용자가 변경함/)).toBeInTheDocument();
    expect(calls.patched[0]?.ifMatch).toBe('"4"');
    expect(elementFields(calls.patched[0]?.body)).toEqual(['a', 'b', 'c']);
    expect(screen.getByRole('button', { name: '다시 불러오기' })).toBeInTheDocument();
  });

  it('서버 검증 오류(400 layout)를 표시한다', async () => {
    setup({ own: { layout: autoLayout, mod: 1 }, patchStatus: 400 });
    renderWithShell('/app/form-designer?table=c_task', routes);
    fireEvent.click(await screen.findByRole('button', { name: '다 추가' }));
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText(/서버 오류/)).toBeInTheDocument();
  });

  it('부모 레이아웃 사용 중이면 표시하고, 저장 시 이 테이블용 레코드를 새로 만든다', async () => {
    const calls = setup({ b: bundle({ resolved_from: 'c_parent/default' }) });
    renderWithShell('/app/form-designer?table=c_task', routes);
    expect(await screen.findByText(/부모 레이아웃 사용 중 \(c_parent\/default\)/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '다 추가' }));
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(calls.posted).toHaveLength(1));
  });

  it('없는 필드·중복 필드가 있는 레이아웃은 저장을 거부하고, 없는 필드는 한 번에 제거할 수 있다', async () => {
    const broken: FormLayout = {
      version: 1,
      sections: [{ id: 'main', title: null, columns: 1, elements: [{ field: 'a' }, { field: 'gone' }, { field: 'a' }] }],
    };
    const calls = setup({ own: { layout: broken, mod: 2 } });
    renderWithShell('/app/form-designer?table=c_task', routes);
    expect(await screen.findByText(/없는\(삭제·비활성\) 필드 1개/)).toBeInTheDocument();
    vi.spyOn(window, 'prompt').mockReturnValue('안내 문구');
    fireEvent.click(screen.getByRole('button', { name: '설명 추가' })); // 변경을 만들어 저장 활성화
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('sections[0].elements[1]: 없는 필드입니다 (gone)')).toBeInTheDocument();
    expect(screen.getByText('sections[0].elements[2]: 중복된 필드입니다 (a)')).toBeInTheDocument();
    expect(calls.patched).toHaveLength(0);

    fireEvent.click(screen.getByRole('button', { name: '모두 제거' }));
    expect(screen.queryByText(/없는\(삭제·비활성\) 필드/)).not.toBeInTheDocument();
  });

  it('미리보기는 현재 레이아웃을 범용 폼 섹션으로 그린다', async () => {
    setup();
    renderWithShell('/app/form-designer?table=c_task', routes);
    fireEvent.click(await screen.findByRole('button', { name: '라 추가' }));
    fireEvent.click(screen.getByRole('button', { name: '미리보기' }));
    expect(screen.getByLabelText('라')).toBeInTheDocument();
    expect(screen.getByLabelText('가')).toBeInTheDocument();
    expect(screen.queryByLabelText('다')).not.toBeInTheDocument();
  });

  it('잘못된 테이블 이름이면 404 페이지', () => {
    setup();
    renderWithShell('/app/form-designer?table=Bad-Name', routes);
    expect(screen.queryByRole('button', { name: '저장' })).not.toBeInTheDocument();
  });
});

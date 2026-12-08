import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import type { FieldInfo } from '../../api/ui';
import { server, user } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { FormView } from './FormView';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b';
const field = (label: string, type: string, extra: Partial<FieldInfo> = {}): FieldInfo => ({
  table: 'c_base',
  label,
  type,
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
  ...extra,
});

interface Call {
  method: string;
  path: string;
  body: unknown;
}

function setup({ roles = ['admin'], rows = [] as Record<string, unknown>[], failCreate = false } = {}) {
  const calls: Call[] = [];
  const queries: string[] = [];
  const pair = (value: string) => ({ value, display_value: value });
  const write = async ({ request }: { request: Request }) => {
    const text = await request.text();
    calls.push({ method: request.method, path: new URL(request.url).pathname.replace('/api/v1/table/', ''), body: text ? JSON.parse(text) : null });
    if (failCreate && request.method === 'POST') return HttpResponse.json({ status: 400, code: 'VALIDATION', detail: '저장 거부' }, { status: 400 });
    return request.method === 'DELETE' ? new HttpResponse(null, { status: 204 }) : HttpResponse.json({ result: { sys_id: 'n1' } });
  };
  const list = ({ request }: { request: Request }) => {
    queries.push(new URL(request.url).searchParams.get('query') ?? '');
    return HttpResponse.json({ result: rows });
  };
  server.use(
    http.get('/api/v1/auth/me', () => HttpResponse.json({ result: { user, tenant: 'demo', roles } })),
    http.get('/api/v1/ui/form/c_task', () =>
      HttpResponse.json({
        result: {
          table: 'c_task',
          label: '작업',
          view: 'default',
          resolved_from: 'auto',
          display_field: 'title',
          layout: { version: 1, sections: [{ id: 'main', title: null, columns: 1, elements: [{ field: 'title' }, { field: 'note' }, { field: 'plain' }] }] },
          fields: { title: field('제목', 'translated_field'), note: field('설명', 'translated_text'), plain: field('일반', 'string') },
          permissions: { create: true, write: true, delete: false },
          related_lists: [],
          tabs: { history: false, versions: false },
          ui_policies: [],
          client_scripts: [],
          ui_scripts: [],
        },
      }),
    ),
    http.get(`/api/v1/table/c_task/${ID}`, () => HttpResponse.json({ result: { title: pair('A^B'), note: pair('Hello'), plain: pair('x') } })),
    http.get('/api/v1/table/sys_translated', list),
    http.get('/api/v1/table/sys_translated_text', list),
    http.post('/api/v1/table/sys_translated', write),
    http.post('/api/v1/table/sys_translated_text', write),
    http.patch('/api/v1/table/sys_translated/:id', write),
    http.delete('/api/v1/table/sys_translated_text/:id', write),
  );
  renderWithShell(`/app/c_task/${ID}`, [{ path: '/app/:table/:sysId', element: <FormView table="c_task" sysId={ID} view="" query={null} /> }]);
  return { calls, queries };
}

const open = async (label: string) => {
  fireEvent.click(await screen.findByRole('button', { name: `${label} 번역` }));
  return screen.findByRole('dialog', { name: `번역: ${label}` });
};

describe('번역 팝업', () => {
  it('원문별 번역: 폼 테이블의 번역을 먼저 고치고 없는 언어는 필드를 정의한 테이블로 만든다', async () => {
    const { calls, queries } = setup({
      rows: [
        { sys_id: 'child', name: 'c_task', language: 'ko', label: '자식 번역', sys_mod_count: 2 },
        { sys_id: 'parent', name: 'c_base', language: 'ko', label: '부모 번역', sys_mod_count: 0 },
      ],
    });
    const dialog = await open('제목');
    const ko = await within(dialog).findByLabelText('한국어');
    expect(ko).toHaveValue('자식 번역');
    // 값 안의 ^는 조건으로 해석되지 않게 이스케이프한다
    expect(queries).toEqual(['nameINc_task,c_base^element=title^value=A^^B']);
    expect(within(dialog).getByText(/같은 원문을 쓰는 모든 레코드/)).toBeInTheDocument();

    fireEvent.change(ko, { target: { value: '새 번역' } });
    fireEvent.change(within(dialog).getByLabelText('English'), { target: { value: 'Title' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '저장' }));
    expect(await screen.findByText('번역을 저장했습니다.')).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(calls).toEqual([
      { method: 'PATCH', path: 'sys_translated/child', body: { label: '새 번역' } },
      { method: 'POST', path: 'sys_translated', body: { name: 'c_base', element: 'title', value: 'A^B', language: 'en', label: 'Title' } },
    ]);
  });

  it('레코드별 번역을 비우면 번역 레코드를 지운다', async () => {
    const { calls, queries } = setup({ rows: [{ sys_id: 't1', language: 'ko', value: '안녕', sys_mod_count: 0 }] });
    const dialog = await open('설명');
    fireEvent.change(await within(dialog).findByLabelText('한국어'), { target: { value: '' } });
    expect(queries).toEqual([`tablename=c_base^fieldname=note^documentkey=${ID}`]);
    fireEvent.click(within(dialog).getByRole('button', { name: '저장' }));
    await waitFor(() => expect(calls).toEqual([{ method: 'DELETE', path: 'sys_translated_text/t1', body: null }]));
  });

  it('저장에 실패하면 입력을 유지하고 서버 오류를 보여 준다', async () => {
    setup({ failCreate: true });
    const dialog = await open('설명');
    fireEvent.change(await within(dialog).findByLabelText('한국어'), { target: { value: '안녕' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '저장' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('저장 거부');
    expect(within(dialog).getByLabelText('한국어')).toHaveValue('안녕');
  });

  it('저장하지 않은 원문은 번역할 수 없고, 일반 필드에는 버튼이 없다', async () => {
    setup();
    const button = await screen.findByRole('button', { name: '제목 번역' });
    expect(button).toBeEnabled();
    expect(screen.queryByRole('button', { name: '일반 번역' })).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('제목'), { target: { value: '바꾼 원문' } });
    expect(button).toBeDisabled();
    expect(screen.getByRole('button', { name: '설명 번역' })).toBeEnabled();
  });

  it('admin이 아니면 번역 버튼이 없다', async () => {
    setup({ roles: ['itil'] });
    await screen.findByLabelText('제목');
    expect(screen.queryByRole('button', { name: /번역/ })).not.toBeInTheDocument();
  });
});

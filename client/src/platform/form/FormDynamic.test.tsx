import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { ClientScriptDef, FieldInfo, FormBundle, UiPolicy } from '../../api/ui';
import { fakeClientScriptWorker } from '../../test/fakeClientScriptWorker';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { FormView } from './FormView';

// jsdom에는 Worker가 없으므로 같은 런타임을 in-process로 연결한다 (격리·시간 제한은 Playwright E2E)
vi.mock('../script/createWorker', () => ({
  canRunScripts: () => true,
  createClientScriptWorker: () => fakeClientScriptWorker(),
}));

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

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

const choices = ['LOW', 'HIGH', 'CRITICAL'].map((v) => ({ value: v, label: v, inactive: false }));

function bundle(extra: Partial<FormBundle> = {}): FormBundle {
  return {
    table: 'c_vuln',
    label: '취약점',
    view: 'default',
    resolved_from: 'auto',
    display_field: 'title',
    layout: {
      version: 1,
      sections: [
        {
          id: 'main',
          title: null,
          columns: 1,
          elements: [{ field: 'title' }, { field: 'severity' }, { field: 'justification' }, { field: 'note' }, { field: 'acl_locked' }, { field: 'dict_required' }],
        },
      ],
    },
    fields: {
      title: field('제목', 'string'),
      severity: field('심각도', 'choice', { choices, default_value: 'LOW' }),
      justification: field('사유', 'string'),
      note: field('메모', 'string'),
      acl_locked: field('ACL 잠김', 'string', { can_write: false, read_only: true }),
      dict_required: field('딕셔너리 필수', 'string', { mandatory: true, default_value: 'v' }),
    },
    permissions: { create: true, write: true, delete: false },
    related_lists: [],
    tabs: { history: false, versions: false },
    ui_policies: [],
    client_scripts: [],
    ui_scripts: [],
    ...extra,
  };
}

const policy = (conditions: string, actions: UiPolicy['actions'], extra: Partial<UiPolicy> = {}): UiPolicy => ({
  sys_id: conditions || 'p',
  table: 'c_vuln',
  short_description: conditions,
  conditions,
  on_load: true,
  reverse_if_false: true,
  order: 100,
  actions,
  ...extra,
});

const act = (f: string, a: Partial<UiPolicy['actions'][number]>) => ({
  field: f,
  visible: 'leave' as const,
  mandatory: 'leave' as const,
  read_only: 'leave' as const,
  ...a,
});

let seq = 0;
const cs = (type: ClientScriptDef['type'], script: string, f: string | null = null): ClientScriptDef => {
  seq += 1;
  return { sys_id: `cs${seq}`, name: `스크립트${seq}`, type, field: f, order: seq, script };
};

const routes = [{ path: '/app/:table/new', element: <FormView table="c_vuln" sysId={null} view="" query={null} /> }];

function open(b: FormBundle, roles: string[] = ['admin']) {
  const posted: unknown[] = [];
  server.use(
    http.get('/api/v1/auth/me', () =>
      HttpResponse.json({ result: { user: { sys_id: 'u1', user_name: 'kim', name: '김', time_zone: 'UTC', language: null }, tenant: 'demo', roles } }),
    ),
    http.get('/api/v1/ui/form/c_vuln', () => HttpResponse.json({ result: b })),
    http.post('/api/v1/table/c_vuln', async ({ request }) => {
      posted.push(await request.json());
      return HttpResponse.json({ result: { sys_id: '00000000-0000-7000-8000-000000000009' } }, { status: 201 });
    }),
  );
  renderWithShell('/app/c_vuln/new', routes);
  return posted;
}

describe('UI Policy (P-08 §7)', () => {
  it('조건부 표시·필수와 reverse_if_false, 값 변경 시 재평가', async () => {
    open(
      bundle({
        ui_policies: [
          policy('severity=CRITICAL', [act('justification', { mandatory: 'true', visible: 'true' })]),
          policy('severity=LOW', [act('note', { read_only: 'true' })], { reverse_if_false: false }),
        ],
      }),
    );
    await screen.findByLabelText(/심각도/);
    // LOW: 사유 숨김(reverse), 메모 읽기전용
    expect(screen.queryByLabelText(/사유/)).not.toBeInTheDocument();
    expect(screen.getByLabelText('메모')).toHaveAttribute('readonly');

    fireEvent.change(screen.getByLabelText(/심각도/), { target: { value: 'CRITICAL' } });
    const justification = await screen.findByLabelText(/사유/);
    expect(justification).toHaveAttribute('aria-required', 'true');
    // reverse_if_false=false 정책은 거짓이 되어도 되돌리지 않는다... 대신 아무것도 적용하지 않으므로 딕셔너리 상태
    expect(screen.getByLabelText('메모')).not.toHaveAttribute('readonly');

    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('필수 입력입니다')).toBeInTheDocument();
  });

  it('ACL 읽기전용·딕셔너리 필수는 정책으로 해제되지 않고, order가 큰 정책이 이긴다', async () => {
    open(
      bundle({
        ui_policies: [
          policy('', [act('acl_locked', { read_only: 'false', mandatory: 'true' }), act('dict_required', { mandatory: 'false' })], { order: 1 }),
          policy('', [act('title', { visible: 'false' })], { order: 10 }),
          policy('', [act('title', { visible: 'true' })], { order: 20 }),
        ],
      }),
    );
    expect(await screen.findByLabelText(/제목/)).toBeInTheDocument();
    expect(screen.getByLabelText('ACL 잠김')).toHaveAttribute('readonly');
    expect(screen.getByLabelText('ACL 잠김')).not.toHaveAttribute('aria-required');
    expect(screen.getByLabelText(/딕셔너리 필수/)).toHaveAttribute('aria-required', 'true');
  });
});

describe('Client Script (P-08 §8)', () => {
  it('onLoad·onChange가 순서대로 실행되고 스크립트 메시지는 텍스트로만 표시된다', async () => {
    open(
      bundle({
        client_scripts: [
          cs('onLoad', "function onLoad() { form.setValue('title', 'loaded'); form.addInfoMessage('<img src=x onerror=\"window.__cs=1\">안내'); }"),
          cs('onChange', "function onChange(o, n) { form.setMandatory('note', n === 'HIGH'); form.showFieldMsg('note', '<b>' + n + '</b>', 'warning'); }", 'severity'),
        ],
      }),
    );
    await waitFor(() => expect(screen.getByLabelText(/제목/)).toHaveValue('loaded'));
    expect(screen.getByText('<img src=x onerror="window.__cs=1">안내')).toBeInTheDocument();
    expect(document.querySelector('img[src="x"]')).toBeNull();

    fireEvent.change(screen.getByLabelText(/심각도/), { target: { value: 'HIGH' } });
    expect(await screen.findByText('<b>HIGH</b>')).toBeInTheDocument();
    expect(screen.getByLabelText(/메모/)).toHaveAttribute('aria-required', 'true');
    expect((window as unknown as { __cs?: number }).__cs).toBeUndefined();
  });

  it('onSubmit이 false·Promise<false>면 저장하지 않고, 통과하면 스크립트가 바꾼 값까지 저장한다', async () => {
    const posted = open(
      bundle({
        client_scripts: [
          cs('onSubmit', "async function onSubmit(a) { await Promise.resolve(); if (form.getValue('title') !== 'ok') { form.addErrorMessage('제목은 ok'); return false; } return true; }"),
          cs('onSubmit', "function onSubmit(a) { form.setValue('note', a); return true; }"),
        ],
      }),
    );
    const title = await screen.findByLabelText(/제목/);
    fireEvent.change(title, { target: { value: 'no' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('제목은 ok')).toBeInTheDocument();
    expect(posted).toHaveLength(0);

    fireEvent.change(title, { target: { value: 'ok' } });
    fireEvent.click(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(posted[0]).toMatchObject({ title: 'ok', note: 'insert' });
  });

  it('onSubmit 예외면 저장을 막고, 스크립트 오류는 admin에게만 표시한다', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const posted = open(bundle({ client_scripts: [cs('onSubmit', "function onSubmit() { throw new Error('boom'); }")] }));
    fireEvent.click(await screen.findByRole('button', { name: '저장' }));
    expect(await screen.findByText('화면 스크립트 오류로 저장하지 못했습니다')).toBeInTheDocument();
    expect(screen.getByText(/화면 스크립트 오류: 스크립트\d+ — Error: boom/)).toBeInTheDocument();
    expect(posted).toHaveLength(0);
  });

  it('일반 사용자에게는 스크립트 오류 상세를 표시하지 않는다', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    open(bundle({ client_scripts: [cs('onLoad', "function onLoad() { throw new Error('secret detail'); }")] }), ['itil']);
    await screen.findByLabelText(/제목/);
    await waitFor(() => expect(console.error).toHaveBeenCalled());
    expect(screen.queryByText(/secret detail/)).not.toBeInTheDocument();
  });
});

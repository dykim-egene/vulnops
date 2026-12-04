import { fireEvent, screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { DisplayRecord } from '../../api/table';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from './formExtensions';
import { OAuthClientPanel } from './OAuthClientPanel';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const CLIENT = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a60';
const rec = (values: Record<string, string>): DisplayRecord =>
  Object.fromEntries(Object.entries(values).map(([k, v]) => [k, { value: v, display_value: v }]));

function render(record: DisplayRecord, onChanged = vi.fn()) {
  renderWithShell('/x', [{ path: '/x', element: <OAuthClientPanel table="sys_oauth_client" sysId={CLIENT} record={record} onChanged={onChanged} /> }]);
  return onChanged;
}

describe('OAuth 클라이언트 secret 패널', () => {
  it('sys_oauth_client 폼에 등록된다', () => {
    expect(formExtensions('sys_oauth_client')).toHaveLength(1);
  });

  it('발급하면 secret을 한 번만 보여 주고 숨기면 다시 볼 수 없다', async () => {
    let calls = 0;
    server.use(
      http.post(`/api/v1/oauth/clients/${CLIENT}/secret`, () => {
        calls++;
        return HttpResponse.json({ result: { client_id: 'demo.abc', client_secret: 's3cr3t-value' } });
      }),
    );
    const onChanged = render(rec({ client_id: 'demo.abc', secret_issued_on: '' }));
    expect(screen.getByText('아직 secret이 없습니다. 발급해야 토큰을 받을 수 있습니다.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Secret 발급' }));
    expect(await screen.findByDisplayValue('s3cr3t-value')).toBeInTheDocument();
    expect(screen.getByText('이 secret은 지금 한 번만 표시됩니다. 안전한 곳에 저장하세요.')).toBeInTheDocument();
    expect(calls).toBe(1);
    expect(onChanged).toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '숨기기' }));
    expect(screen.queryByDisplayValue('s3cr3t-value')).not.toBeInTheDocument();
  });

  it('이미 발급됐으면 재발급 전에 확인하고, 취소하면 호출하지 않는다', () => {
    const post = vi.fn();
    server.use(http.post(`/api/v1/oauth/clients/${CLIENT}/secret`, () => { post(); return HttpResponse.json({ result: {} }); }));
    vi.spyOn(window, 'confirm').mockReturnValue(false);
    render(rec({ client_id: 'demo.abc', secret_issued_on: '2026-12-04 10:00:00' }));

    fireEvent.click(screen.getByRole('button', { name: 'Secret 재발급' }));
    expect(window.confirm).toHaveBeenCalled();
    expect(post).not.toHaveBeenCalled();
  });

  it('권한이 없으면 서버 오류 메시지를 보여 준다', async () => {
    server.use(
      http.post(`/api/v1/oauth/clients/${CLIENT}/secret`, () =>
        HttpResponse.json(
          { status: 403, code: 'FORBIDDEN', detail: 'security_admin 역할을 활성화해야 secret을 발급할 수 있습니다' },
          { status: 403, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    );
    render(rec({ client_id: 'demo.abc', secret_issued_on: '' }));
    fireEvent.click(screen.getByRole('button', { name: 'Secret 발급' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('security_admin');
  });
});

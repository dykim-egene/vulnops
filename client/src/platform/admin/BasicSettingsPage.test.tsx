import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { resetAuthState, server, user } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { BasicSettingsPage } from './BasicSettingsPage';

beforeAll(() => server.listen());
beforeEach(resetAuthState);
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const routes = [{ path: '/app/basic-settings', element: <BasicSettingsPage /> }];

function setup(roles: string[]) {
  const values: Record<string, string> = { date_format: 'yyyy-MM-dd', time_format: 'HH:mm:ss', first_day_of_week: 'monday' };
  const saved: [string, unknown][] = [];
  server.use(
    http.get('/api/v1/auth/me', () =>
      HttpResponse.json({ result: { user: { ...user, time_zone: 'Asia/Seoul' }, tenant: 'demo', roles, elevated_roles: [], impersonator: null } }),
    ),
    http.get('/api/v1/table/sys_properties', () =>
      HttpResponse.json({ result: Object.entries(values).map(([n, value]) => ({ sys_id: n, name: `vulnops.sys.${n}`, value })) }),
    ),
    http.patch('/api/v1/table/sys_properties/:id', async ({ params, request }) => {
      const { value } = (await request.json()) as { value: string };
      values[String(params.id)] = value;
      saved.push([String(params.id), value]);
      return HttpResponse.json({ result: {} });
    }),
  );
  renderWithShell('/app/basic-settings', routes);
  return saved;
}

describe('기본 설정', () => {
  it('고른 형식을 미리 보여 주고 바뀐 속성만 저장한다', async () => {
    const saved = setup(['admin']);
    const date = await screen.findByLabelText('날짜 형식');
    const preview = screen.getByRole('status', { name: '미리보기' });
    expect(preview).toHaveTextContent('2026-12-31 15:05:09');
    expect(screen.getByRole('button', { name: '저장' })).toBeDisabled();

    fireEvent.change(date, { target: { value: 'dd/MM/yyyy' } });
    fireEvent.change(screen.getByLabelText('시간 형식'), { target: { value: 'hh:mm a' } });
    expect(preview).toHaveTextContent('31/12/2026 03:05 오후');
    fireEvent.click(screen.getByRole('button', { name: '저장' }));

    expect(await screen.findByText('저장했습니다.')).toBeInTheDocument();
    expect(saved).toEqual([
      ['date_format', 'dd/MM/yyyy'],
      ['time_format', 'hh:mm a'],
    ]);
    await waitFor(() => expect(screen.getByRole('button', { name: '저장' })).toBeDisabled());
    expect(date).toHaveValue('dd/MM/yyyy');
  });

  it('admin이 아니면 설정을 보여 주지 않는다', async () => {
    setup(['itil']);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(screen.queryByLabelText('날짜 형식')).not.toBeInTheDocument();
  });
});

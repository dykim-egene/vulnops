import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { MyNotificationsPage } from '../../app/pages/MyNotificationsPage';
import { formExtensions } from './formExtensions';
import { declaredVariables, NotificationPanel } from './NotificationPanel';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a82';
const USER = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a83';
const pair = (value: string | null, display = value) => ({ value, display_value: display });

describe('알림 패널', () => {
  it('알림·템플릿·레이아웃에 등록된다', () => {
    for (const table of ['sysevent_email_action', 'sysevent_email_template', 'sys_email_layout']) {
      expect(formExtensions(table)).toHaveLength(1);
    }
  });

  it('선언한 변수 이름만 읽는다', () => {
    expect(declaredVariables('[{"name":"a"},{"type":"x"},{"name":"b"}]')).toEqual(['a', 'b']);
    expect(declaredVariables('not json')).toEqual([]);
  });

  it('저장한 값으로 변수를 찾고, 누르면 복사한다', async () => {
    let asked = '';
    server.use(
      http.get('/api/v1/notifications/variables', ({ request }) => {
        asked = new URL(request.url).search;
        return HttpResponse.json({
          result: {
            table: 'incident',
            displayField: 'number',
            variables: [
              { variable: '${number}', label: '번호', group: 'record' },
              { variable: '${var.ticket}', label: 'ticket', group: 'var' },
            ],
          },
        });
      }),
    );
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    renderWithShell('/x', [
      {
        path: '/x',
        element: (
          <NotificationPanel
            table="sysevent_email_action"
            sysId={ID}
            record={{ table_name: pair('incident'), send_when: pair('called'), variables: pair('[{"name":"ticket"}]') }}
            onChanged={vi.fn()}
          />
        ),
      },
    ]);
    fireEvent.click(await screen.findByText('${var.ticket}'));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith('${var.ticket}'));
    expect(asked).toContain('table=incident');
    expect(asked).toContain('send_when=called');
    expect(asked).toContain('variables=ticket');
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: '번호' } });
    expect(screen.queryByText('${var.ticket}')).toBeNull();
  });

  it('레이아웃에는 미리보기가 없다', async () => {
    server.use(
      http.get('/api/v1/notifications/variables', () =>
        HttpResponse.json({
          result: { table: null, displayField: null, variables: [{ variable: '${body}', label: '메일 본문', group: 'layout' }] },
        }),
      ),
    );
    renderWithShell('/x', [
      { path: '/x', element: <NotificationPanel table="sys_email_layout" sysId={ID} record={{}} onChanged={vi.fn()} /> },
    ]);
    expect(await screen.findByText('${body}')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '미리보기 보기' })).toBeNull();
  });
});

describe('내 알림 설정', () => {
  it('알림을 끄고, 필수 알림은 끌 수 없다', async () => {
    let put: unknown = null;
    server.use(
      http.get('/api/v1/notifications/preferences', () =>
        HttpResponse.json({
          result: [
            { sysId: ID, name: '담당 배정', description: '담당자가 되면', mandatory: false, enabled: true },
            { sysId: USER, name: '보안 공지', description: null, mandatory: true, enabled: true },
          ],
        }),
      ),
      http.put(`/api/v1/notifications/preferences/${ID}`, async ({ request }) => {
        put = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithShell('/app/my-notifications', [{ path: '/app/my-notifications', element: <MyNotificationsPage /> }]);
    const optional = await screen.findByRole('checkbox', { name: /담당 배정/ });
    expect(screen.getByRole('checkbox', { name: /보안 공지/ })).toBeDisabled();
    fireEvent.click(optional);
    await waitFor(() => expect(put).toEqual({ enabled: false }));
  });
});

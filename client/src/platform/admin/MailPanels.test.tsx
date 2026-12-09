import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { EmailPanel } from './EmailPanel';
import { formExtensions } from './formExtensions';
import { MailAccountPanel } from './MailAccountPanel';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a81';
const pair = (value: string | null, display = value) => ({ value, display_value: display });

function renderEmail(state: string) {
  const onChanged = vi.fn();
  renderWithShell('/x', [
    { path: '/x', element: <EmailPanel table="sys_email" sysId={ID} record={{ state: pair(state) }} onChanged={onChanged} /> },
  ]);
  return onChanged;
}

function renderAccount(status: object) {
  server.use(http.get('/api/v1/email/status', () => HttpResponse.json({ result: status })));
  renderWithShell('/x', [
    {
      path: '/x',
      element: <MailAccountPanel table="sys_email_account" sysId={ID} record={{ sys_mod_count: pair('1') }} onChanged={vi.fn()} />,
    },
  ]);
}

describe('메일 패널', () => {
  it('메일과 메일 설정에 등록되고 발송 로그에는 동작이 없다', () => {
    expect(formExtensions('sys_email')).toHaveLength(1);
    expect(formExtensions('sys_email_account')).toHaveLength(1);
    expect(formExtensions('sys_email_log')).toHaveLength(0);
  });

  it('확인이 필요한 메일은 중복될 수 있다고 알리고 다시 보낸다', async () => {
    server.use(http.post(`/api/v1/email/${ID}/resend`, () => new HttpResponse(null, { status: 204 })));
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
    const onChanged = renderEmail('needs_check');
    fireEvent.click(await screen.findByRole('button', { name: '다시 보내기' }));
    expect(confirm.mock.calls[0]?.[0]).toContain('중복될 수 있습니다');
    await waitFor(() => expect(onChanged).toHaveBeenCalledOnce());
  });

  it('보낸 메일에는 다시 보내기가 없다', async () => {
    renderEmail('sent');
    expect(await screen.findByText('현재 상태에서 할 수 있는 동작이 없습니다.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '다시 보내기' })).toBeNull();
  });
});

describe('메일 설정 패널', () => {
  it('환경이 제한하는 발송 방식과 서버 설정 여부를 알린다', async () => {
    renderAccount({ mode: 'test', limitedByEnvironment: true, serverReady: false, testAddress: 'qa@x.io' });
    expect(await screen.findByText('모든 메일을 qa@x.io(으)로 보냅니다.')).toBeInTheDocument();
    expect(screen.getByText(/이 환경에서 발송을 제한하고 있어/)).toBeInTheDocument();
    expect(screen.getByText('메일 서버가 설정되지 않았습니다.')).toBeInTheDocument();
  });

  it('시험 메일을 보내고 결과 링크를 보여 준다', async () => {
    server.use(http.post('/api/v1/email/test', () => HttpResponse.json({ result: { sysId: ID } })));
    renderAccount({ mode: 'on', limitedByEnvironment: false, serverReady: true, testAddress: null });
    fireEvent.click(await screen.findByRole('button', { name: '나에게 시험 메일 보내기' }));
    expect(await screen.findByRole('link', { name: '결과 보기' })).toHaveAttribute('href', expect.stringContaining(ID));
  });

  it('주소가 없으면 서버 오류를 보여 준다', async () => {
    server.use(
      http.post('/api/v1/email/test', () =>
        HttpResponse.json({ title: 'Bad Request', status: 400, detail: '주소가 없습니다', code: 'MAIL_NO_ADDRESS' }, { status: 400 }),
      ),
    );
    renderAccount({ mode: 'on', limitedByEnvironment: false, serverReady: true, testAddress: null });
    fireEvent.click(await screen.findByRole('button', { name: '나에게 시험 메일 보내기' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('주소가 없습니다');
  });
});

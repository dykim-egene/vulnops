import { afterEach, describe, expect, it, vi } from 'vitest';
import { IncludeCalls } from '../script/includeCalls';
import { MAX_HEIGHT, PageBridge, validateFrameMessage, type PageContent, type PageHost } from './pageBridge';

const USER = { sys_id: 'u1', user_name: 'kim', name: 'Kim', roles: ['itil'] };
const content = (user: PageContent['user']): PageContent => ({ html: '', css: '', script: '', messages: {}, params: {}, user });

/** 프레임 쪽 포트를 받아 시험이 프레임 역할을 한다 */
function connect(user: PageContent['user'], call = vi.fn().mockResolvedValue({ n: 1 })) {
  const host = {
    onHeight: vi.fn<PageHost['onHeight']>(),
    onNavigate: vi.fn<PageHost['onNavigate']>(),
    onExternalLink: vi.fn<PageHost['onExternalLink']>(),
    onError: vi.fn<PageHost['onError']>(),
  };
  let port: MessagePort | undefined;
  const frame = { postMessage: (_m: unknown, _o: string, transfer: MessagePort[]) => (port = transfer[0]) } as unknown as Window;
  const bridge = new PageBridge(frame, content(user), host, new IncludeCalls(call));
  if (!port) throw new Error('no port');
  const received: Record<string, unknown>[] = [];
  port.onmessage = (e: MessageEvent<Record<string, unknown>>) => received.push(e.data);
  return { bridge, host, call, received, send: (m: unknown) => port?.postMessage(m) };
}

const include = (call_id: number, extra: Record<string, unknown> = {}) => ({ type: 'include', call_id, api_name: 'Stats', method: 'run', params: {}, ...extra });

afterEach(() => vi.restoreAllMocks());

describe('프레임 메시지 검사 (P-20 §5)', () => {
  it('허용 목록 밖이거나 형식이 틀리면 버린다', () => {
    for (const bad of [
      null,
      'ready',
      [],
      { type: 'eval', code: '1' },
      { type: 'navigate', path: 'https://evil.example' },
      { type: 'navigate', path: '//evil.example' },
      { type: 'navigate', path: 'javascript:alert(1)' },
      { type: 'navigate', path: '/login' },
      { type: 'navigate', path: `/p/${'a'.repeat(2000)}` },
      { type: 'navigate', path: { toString: '/p/x' } },
      { type: 'link', url: 'javascript:alert(1)' },
      { type: 'link', url: 'data:text/html,x' },
      { type: 'height', height: -1 },
      { type: 'height', height: Number.NaN },
      { type: 'height', height: '100' },
      { type: 'error', message: 1 },
      include(1, { api_name: '../auth/logout' }),
      include(1, { method: 'a/b' }),
      include(1, { call_id: 'x' }),
      include(1, { params: 'a'.repeat(70_000) }),
    ]) {
      expect(validateFrameMessage(bad), JSON.stringify(bad)?.slice(0, 80)).toBeNull();
    }
  });

  it('허용한 메시지는 필요한 값만 남기고 길이를 제한한다', () => {
    expect(validateFrameMessage({ type: 'navigate', path: '/p/x?a=1', extra: 1 })).toEqual({ type: 'navigate', path: '/p/x?a=1' });
    expect(validateFrameMessage({ type: 'height', height: 1e9 })).toEqual({ type: 'height', height: MAX_HEIGHT });
    const error = validateFrameMessage({ type: 'error', message: 'x'.repeat(5000), line: 3, column: 'y' });
    expect(error).toMatchObject({ type: 'error', line: 3, column: undefined });
    expect((error as { message: string }).message).toHaveLength(1000);
  });
});

describe('PageBridge', () => {
  it('내용은 한 번만 보내고 토큰은 넘기지 않는다', async () => {
    const { send, received } = connect(USER);
    send({ type: 'ready' });
    send({ type: 'ready' });
    await vi.waitFor(() => expect(received).toHaveLength(1));
    await new Promise((r) => setTimeout(r, 20));
    expect(received).toHaveLength(1);
    expect(Object.keys(received[0] ?? {}).sort()).toEqual(
      ['css', 'html', 'language', 'messages', 'params', 'roles', 'script', 'theme', 'type', 'user'],
    );
    expect(received[0]?.user).toEqual({ sys_id: 'u1', user_name: 'kim', name: 'Kim' });
  });

  it('callInclude는 동시 4건까지만 서버를 부른다', async () => {
    const pending: ((v: unknown) => void)[] = [];
    const { send, received, call } = connect(USER, vi.fn(() => new Promise((r) => pending.push(r))));
    for (let i = 1; i <= 5; i++) send(include(i));
    await vi.waitFor(() => expect(received).toHaveLength(1));
    expect(received[0]).toMatchObject({ call_id: 5, ok: false, error: { status: 429 } });
    expect(call).toHaveBeenCalledTimes(4);
    pending.forEach((r) => r('ok'));
    await vi.waitFor(() => expect(received).toHaveLength(5));
  });

  it('공개 페이지의 callInclude는 서버를 부르지 않고 실패한다', async () => {
    const { send, received, call } = connect(null);
    send(include(1));
    await vi.waitFor(() => expect(received).toHaveLength(1));
    expect(received[0]).toMatchObject({ ok: false, error: { status: 403, code: 'PUBLIC_PAGE' } });
    expect(call).not.toHaveBeenCalled();
  });

  it('링크는 내부 이동과 외부 확인으로 나누고, 닫은 뒤에는 무시한다', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const { send, host, bridge } = connect(USER);
    send({ type: 'link', url: '/app/home' });
    send({ type: 'link', url: 'https://example.com/a' });
    send({ type: 'link', url: 'mailto:a@example.com' });
    await vi.waitFor(() => expect(host.onExternalLink).toHaveBeenCalledWith('https://example.com/a'));
    expect(host.onNavigate.mock.calls).toEqual([['/app/home']]);
    bridge.dispose();
    send({ type: 'navigate', path: '/p/x' });
    await new Promise((r) => setTimeout(r, 20));
    expect(host.onNavigate).toHaveBeenCalledTimes(1);
  });
});

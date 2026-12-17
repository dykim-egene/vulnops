import { callAjax } from '../../api/ui';
import { isAppPath, toSafeLink } from '../../shared/url';
import { IncludeCalls, isIncludeRequest, isObject, type IncludeRequest } from '../script/includeCalls';
import { MAX_MESSAGE, type IncludeError } from '../script/workerProtocol';

/**
 * 격리 프레임(`pageFrame.html`)과 주고받는 메시지 (P-20 §5, ADR-009). 프레임이 보낸 것은 모두 신뢰하지 않는다:
 * 허용 목록·타입·길이가 맞는 것만 처리하고 나머지는 버린다. 토큰은 넘기지 않는다.
 */

export interface PageUser {
  sys_id: string;
  user_name: string;
  name: string;
  roles: string[];
}

export interface PageContent {
  html: string;
  css: string;
  script: string;
  messages: Record<string, string>;
  params: Record<string, string>;
  /** 공개 페이지는 로그인한 사용자가 열어도 null. null이면 서버 호출도 할 수 없다 */
  user: PageUser | null;
}

export interface PageScriptError {
  message: string;
  line?: number;
  column?: number;
}

export interface PageHost {
  onHeight(height: number): void;
  onNavigate(path: string): void;
  onExternalLink(url: string): void;
  onError(error: PageScriptError): void;
}

export type FrameMessage =
  | { type: 'ready' }
  | ({ type: 'include' } & IncludeRequest)
  | { type: 'navigate'; path: string }
  | { type: 'link'; url: string }
  | { type: 'height'; height: number }
  | ({ type: 'error' } & PageScriptError);

export const MAX_HEIGHT = 20_000;
const MAX_URL = 2000;
const THEME = [
  '--color-bg', '--color-surface', '--color-text', '--color-muted', '--color-border', '--color-hover', '--color-accent',
  '--color-accent-weak', '--color-mark', '--color-danger', '--color-warning-bg', '--color-warning-text', '--radius',
] as const;

const isUrl = (v: unknown): v is string => typeof v === 'string' && v.length <= MAX_URL;
const position = (v: unknown) => (typeof v === 'number' && Number.isSafeInteger(v) && v > 0 ? v : undefined);

export function validateFrameMessage(data: unknown): FrameMessage | null {
  if (!isObject(data)) return null;
  switch (data.type) {
    case 'ready':
      return { type: 'ready' };
    case 'include':
      return isIncludeRequest(data) ? (data as unknown as FrameMessage) : null;
    case 'navigate':
      return isUrl(data.path) && isAppPath(data.path) ? { type: 'navigate', path: data.path } : null;
    case 'link':
      return isUrl(data.url) && toSafeLink(data.url) ? { type: 'link', url: data.url } : null;
    case 'height':
      return typeof data.height === 'number' && Number.isFinite(data.height) && data.height >= 0
        ? { type: 'height', height: Math.min(Math.ceil(data.height), MAX_HEIGHT) }
        : null;
    case 'error':
      return typeof data.message === 'string'
        ? { type: 'error', message: data.message.slice(0, MAX_MESSAGE), line: position(data.line), column: position(data.column) }
        : null;
    default:
      return null;
  }
}

/** 플랫폼 색 (CSS 변수). 페이지 CSS에서 `var(--color-accent)`처럼 쓴다 */
function theme(): Record<string, string> {
  const style = getComputedStyle(document.documentElement);
  return Object.fromEntries(THEME.map((name) => [name, style.getPropertyValue(name).trim()]));
}

/** 호출 제한은 탭 전체에 하나: 페이지가 자신을 다시 열어 제한을 초기화하지 못하게 한다 */
const pageCalls = new IncludeCalls(callAjax);
const PUBLIC_PAGE: IncludeError = { status: 403, code: 'PUBLIC_PAGE', message: 'callInclude is not available on public pages' };

export class PageBridge {
  private readonly port: MessagePort;
  private disposed = false;
  private started = false;
  private readonly content: PageContent;
  private readonly host: PageHost;
  private readonly calls: IncludeCalls;

  constructor(frame: Window, content: PageContent, host: PageHost, calls: IncludeCalls = pageCalls) {
    this.content = content;
    this.host = host;
    this.calls = calls;
    const { port1, port2 } = new MessageChannel();
    this.port = port1;
    port1.onmessage = (e: MessageEvent<unknown>) => this.receive(e.data);
    // 프레임 출처가 null이라 대상 출처를 지정할 수 없다. 받은 포트로 오가는 내용에 비밀값은 없다
    frame.postMessage({ type: 'connect' }, '*', [port2]);
  }

  dispose(): void {
    this.disposed = true;
    this.port.onmessage = null;
    this.port.close();
  }

  private receive(data: unknown): void {
    if (this.disposed) return;
    const m = validateFrameMessage(data);
    if (!m) {
      console.warn('[ui-page] dropped a message that is not allowed');
      return;
    }
    switch (m.type) {
      case 'ready':
        if (!this.started) this.init();
        return;
      case 'include':
        void this.include(m);
        return;
      case 'navigate':
        this.host.onNavigate(m.path);
        return;
      case 'link': {
        const link = toSafeLink(m.url);
        if (link?.kind === 'internal') this.host.onNavigate(link.to);
        else if (link) this.host.onExternalLink(link.href);
        return;
      }
      case 'height':
        this.host.onHeight(m.height);
        return;
      case 'error':
        this.host.onError({ message: m.message, line: m.line, column: m.column });
    }
  }

  private init(): void {
    this.started = true;
    const { user, ...content } = this.content;
    this.port.postMessage({
      type: 'init',
      ...content,
      user: user && { sys_id: user.sys_id, user_name: user.user_name, name: user.name },
      roles: user?.roles ?? [],
      theme: theme(),
      language: document.documentElement.lang,
    });
  }

  private async include(m: IncludeRequest): Promise<void> {
    const outcome = this.content.user
      ? await this.calls.run(m.api_name, m.method, m.params)
      : ({ ok: false, error: PUBLIC_PAGE } as const);
    if (!this.disposed) this.port.postMessage({ type: 'include_result', call_id: m.call_id, ...outcome });
  }
}

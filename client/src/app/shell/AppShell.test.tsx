import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api/navigation';
import type { NavModule, NavigatorTree } from '../../api/navigation';
import { App } from '../App';

// 셸 테스트는 로그인된 상태에서 시작한다 (인증 흐름은 auth/*.test.tsx)
const logoutMock = vi.fn().mockResolvedValue(undefined);
const impersonateMock = vi.fn().mockResolvedValue(undefined);
const endImpersonationMock = vi.fn().mockResolvedValue(undefined);
vi.mock('../auth/AuthProvider', () => ({
  AuthProvider: ({ children }: { children: ReactNode }) => children,
  useAuth: () => ({
    status: 'authenticated',
    user: null,
    login: vi.fn(),
    logout: logoutMock,
    impersonate: impersonateMock,
    endImpersonation: endImpersonationMock,
  }),
}));

vi.mock('../../api/updateSet', () => ({
  fetchCurrentUpdateSet: vi.fn().mockResolvedValue({ sysId: null, name: null, state: null, application: null }),
  fetchInProgressUpdateSets: vi.fn().mockResolvedValue([]),
  setCurrentUpdateSet: vi.fn(),
}));

vi.mock('../../api/navigation', () => ({
  fetchNavigator: vi.fn(),
  fetchCurrentUser: vi.fn(),
  fetchHomePage: vi.fn(),
}));

const mod = (sys_id: string, title: string, fields: Partial<NavModule>): NavModule => ({
  sys_id,
  title,
  link_type: 'LIST',
  table: null,
  filter: '',
  view: '',
  url: null,
  target: 'self',
  hint: null,
  ...fields,
});

const tree: NavigatorTree = {
  applications: [
    {
      sys_id: 'app-def',
      title: '시스템 정의',
      hint: null,
      modules: [
        mod('m-table', '테이블', { table: 't_table', url: '/app/t_table/list' }),
        mod('m-dict', '딕셔너리', { table: 't_dict', url: '/app/t_dict/list' }),
      ],
    },
    {
      sys_id: 'app-sec',
      title: '보안',
      hint: null,
      modules: [
        mod('m-sep', '사용자 관리', { link_type: 'SEPARATOR' }),
        mod('m-user', '사용자', { table: 't_user', url: '/app/t_user/list' }),
        mod('m-new-user', '새 사용자', { link_type: 'NEW', table: 't_user', url: '/app/t_user/new' }),
        mod('m-bad', '위험 링크', { link_type: 'URL', url: 'javascript:alert(1)' }),
        mod('m-ext', '외부 문서', { link_type: 'URL', url: 'https://example.com/docs', target: 'blank' }),
      ],
    },
    {
      sys_id: 'app-hidden',
      title: '숨김 앱',
      hint: null,
      modules: [mod('m-bad2', '위험 링크 2', { link_type: 'URL', url: 'javascript:alert(2)' })],
    },
  ],
};

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname + location.search}</output>;
}

function renderShell(path = '/') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <App />
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const location = () => screen.getByTestId('location').textContent;
const navigator = () => screen.getByRole('navigation', { name: '내비게이터' });
const queryNavigator = () => screen.queryByRole('navigation', { name: '내비게이터' });
const expandApp = (title: string) => fireEvent.click(within(navigator()).getByRole('button', { name: title }));

beforeEach(() => {
  vi.mocked(api.fetchNavigator).mockResolvedValue(structuredClone(tree));
  vi.mocked(api.fetchCurrentUser).mockResolvedValue({
    user_name: 'tester',
    name: '테스트 사용자',
    roles: ['itil'],
    impersonator: null,
  });
  vi.mocked(api.fetchHomePage).mockResolvedValue({ user_preference: null, system_property: null });
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ status: 'UP' }))));
});

afterEach(() => vi.unstubAllGlobals());

describe('홈 페이지', () => {
  it('/ 접속 시 기본 홈으로 이동해 Main을 표시한다', async () => {
    renderShell('/');
    expect(await screen.findByRole('heading', { name: 'Main' })).toBeInTheDocument();
    expect(location()).toBe('/app/home');
    // 제목은 effect에서 설정되므로 기다린다 (CI에서 간헐 실패)
    await waitFor(() => expect(document.title).toBe('홈 | VulnOps'));
  });

  it('사용자 설정이 시스템 속성보다 우선한다', async () => {
    vi.mocked(api.fetchHomePage).mockResolvedValue({ user_preference: '/app/t_user/list', system_property: '/app/t_dict/list' });
    renderShell('/');
    expect(await screen.findByRole('heading', { name: '사용자' })).toBeInTheDocument();
    expect(location()).toBe('/app/t_user/list');
  });

  it('내부 경로가 아닌 설정은 무시한다', async () => {
    vi.mocked(api.fetchHomePage).mockResolvedValue({ user_preference: 'https://evil.example.com', system_property: '/app/t_dict/list' });
    renderShell('/');
    expect(await screen.findByRole('heading', { name: '딕셔너리' })).toBeInTheDocument();
  });
});

describe('내비게이터', () => {
  it('메뉴를 순서대로 표시하고 구분선·위험 링크·빈 애플리케이션을 처리한다', async () => {
    renderShell('/app/home');
    const nav = navigator();
    const appButtons = await within(nav).findAllByRole('button', { expanded: false });
    expect(appButtons.map((b) => b.textContent)).toEqual(['시스템 정의', '보안']);

    expandApp('보안');
    expect(within(nav).getByText('사용자 관리').closest('a')).toBeNull();
    expect(within(nav).queryByText('위험 링크')).not.toBeInTheDocument();
    const external = within(nav).getByRole('link', { name: /외부 문서/ });
    expect(external).toHaveAttribute('href', 'https://example.com/docs');
    expect(external).toHaveAttribute('target', '_blank');
    expect(external).toHaveAttribute('rel', 'noopener noreferrer');
    expect(within(nav).getByRole('link', { name: '새 사용자' })).toHaveAttribute('href', '/app/t_user/new');
  });

  it('필터는 일치하는 모듈만 남기고 애플리케이션을 펼친다', async () => {
    renderShell('/app/home');
    await within(navigator()).findByRole('button', { name: '보안' });
    const filter = screen.getByRole('searchbox', { name: '메뉴 필터' });

    fireEvent.change(filter, { target: { value: '사용' } });
    const nav = navigator();
    expect(within(nav).getByRole('link', { name: '사용자' })).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: '새 사용자' })).toBeInTheDocument();
    expect(within(nav).queryByRole('link', { name: '테이블' })).not.toBeInTheDocument();
    expect(within(nav).queryByText('사용자 관리')).not.toBeInTheDocument();
    expect(within(nav).getAllByText('사용')[0]?.tagName).toBe('MARK');

    fireEvent.change(filter, { target: { value: '시스템' } });
    expect(within(nav).getByRole('link', { name: '테이블' })).toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: '딕셔너리' })).toBeInTheDocument();

    fireEvent.change(filter, { target: { value: 'zzz' } });
    expect(within(nav).getByText('결과 없음')).toBeInTheDocument();
  });

  it('고정 상태: 모듈을 누르면 이동하고 강조되며 내비게이터는 유지된다', async () => {
    renderShell('/app/home');
    await within(navigator()).findByRole('button', { name: '시스템 정의' });
    expandApp('시스템 정의');
    fireEvent.click(within(navigator()).getByRole('link', { name: '테이블' }));

    expect(location()).toBe('/app/t_table/list');
    expect(await screen.findByRole('heading', { name: '테이블' })).toBeInTheDocument();
    expect(within(navigator()).getByRole('link', { name: '테이블' })).toHaveAttribute('aria-current', 'page');
  });

  it('현재 페이지의 애플리케이션은 처음부터 펼쳐진다', async () => {
    renderShell('/app/t_dict/list');
    expect(await within(navigator()).findByRole('link', { name: '딕셔너리' })).toHaveAttribute('aria-current', 'page');
  });

  it('메뉴 토글은 고정 상태에서 내비게이터를 접고 펼친다', async () => {
    renderShell('/app/home');
    await screen.findByRole('heading', { name: 'Main' });
    const toggle = screen.getByRole('button', { name: '내비게이터 열기/닫기' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    fireEvent.click(toggle);
    expect(queryNavigator()).not.toBeInTheDocument();
    fireEvent.click(toggle);
    expect(navigator()).toBeInTheDocument();
  });

  it('고정 해제: 오버레이로 동작하고 모듈 선택·Esc·바깥 클릭으로 닫힌다', async () => {
    renderShell('/app/home');
    await within(navigator()).findByRole('button', { name: '시스템 정의' });
    const toggle = screen.getByRole('button', { name: '내비게이터 열기/닫기' });

    fireEvent.click(screen.getByRole('button', { name: '내비게이터 고정 해제' }));
    expect(screen.getByTestId('navigator-backdrop')).toBeInTheDocument();
    expect(screen.getByRole('searchbox', { name: '메뉴 필터' })).toHaveFocus();

    // 모듈 선택 → 닫힘
    expandApp('시스템 정의');
    fireEvent.click(within(navigator()).getByRole('link', { name: '테이블' }));
    expect(queryNavigator()).not.toBeInTheDocument();
    expect(location()).toBe('/app/t_table/list');

    // Esc → 닫히고 토글로 포커스 복귀
    fireEvent.click(toggle);
    expect(navigator()).toBeInTheDocument();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(queryNavigator()).not.toBeInTheDocument();
    expect(toggle).toHaveFocus();

    // 바깥(backdrop) 클릭 → 닫힘
    fireEvent.click(toggle);
    fireEvent.click(screen.getByTestId('navigator-backdrop'));
    expect(queryNavigator()).not.toBeInTheDocument();

    // 다시 고정
    fireEvent.click(toggle);
    fireEvent.click(screen.getByRole('button', { name: '내비게이터 고정' }));
    expect(screen.queryByTestId('navigator-backdrop')).not.toBeInTheDocument();
    expect(navigator()).toBeInTheDocument();
  });
});

describe('히스토리·즐겨찾기', () => {
  async function visit(appTitle: string, moduleTitle: string) {
    const nav = navigator();
    if (!within(nav).queryByRole('link', { name: moduleTitle })) expandApp(appTitle);
    fireEvent.click(within(nav).getByRole('link', { name: moduleTitle }));
    await screen.findByRole('heading', { name: moduleTitle });
  }

  it('방문 페이지가 최신순으로 쌓이고 재방문은 맨 위로 올라간다', async () => {
    renderShell('/app/home');
    await within(navigator()).findByRole('button', { name: '시스템 정의' });
    await visit('시스템 정의', '테이블');
    await visit('시스템 정의', '딕셔너리');
    await visit('시스템 정의', '테이블');

    fireEvent.click(screen.getByRole('button', { name: '히스토리' }));
    const panel = screen.getByRole('region', { name: '히스토리' });
    expect(within(panel).getAllByRole('link').map((a) => a.textContent)).toEqual(['테이블', '딕셔너리', '홈']);

    // 바깥 클릭으로 닫힘
    fireEvent.pointerDown(document.body);
    expect(screen.queryByRole('region', { name: '히스토리' })).not.toBeInTheDocument();

    // 내비게이터 히스토리 탭에도 같은 순서
    fireEvent.click(within(navigator()).getByRole('tab', { name: '히스토리' }));
    expect(within(screen.getByRole('tabpanel')).getAllByRole('link').map((a) => a.textContent)).toEqual([
      '테이블',
      '딕셔너리',
      '홈',
    ]);
  });

  it('모듈 즐겨찾기 추가·제거가 상단 드롭다운과 즐겨찾기 탭에 반영된다', async () => {
    renderShell('/app/home');
    await within(navigator()).findByRole('button', { name: '시스템 정의' });
    expandApp('시스템 정의');
    fireEvent.click(screen.getByRole('button', { name: '테이블 즐겨찾기 추가' }));

    fireEvent.click(screen.getByRole('button', { name: '즐겨찾기' }));
    const panel = screen.getByRole('region', { name: '즐겨찾기' });
    expect(within(panel).getByRole('link', { name: '테이블' })).toHaveAttribute('href', '/app/t_table/list');

    // "내비게이터에서 관리" → 즐겨찾기 탭
    fireEvent.click(within(panel).getByRole('button', { name: '내비게이터에서 관리' }));
    expect(within(navigator()).getByRole('tab', { name: '즐겨찾기' })).toHaveAttribute('aria-selected', 'true');
    fireEvent.click(within(screen.getByRole('tabpanel')).getByRole('button', { name: '테이블 즐겨찾기 제거' }));
    expect(within(screen.getByRole('tabpanel')).getByText('즐겨찾기가 없습니다.')).toBeInTheDocument();
  });
});

describe('상단바', () => {
  it('전역 검색은 모듈·히스토리를 보여 주고 Enter 시 검색 페이지로 이동한다', async () => {
    renderShell('/app/home');
    await screen.findByRole('heading', { name: 'Main' });
    await within(navigator()).findByRole('button', { name: '시스템 정의' });
    const input = screen.getByRole('searchbox', { name: '검색' });

    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: '딕' } });
    const results = screen.getByRole('region', { name: '검색' });
    const link = within(results).getByRole('link', { name: /딕셔너리/ });
    expect(link).toHaveAttribute('href', '/app/t_dict/list');

    fireEvent.change(input, { target: { value: '홈' } });
    expect(within(screen.getByRole('region', { name: '검색' })).getByText('최근 방문')).toBeInTheDocument();

    fireEvent.submit(screen.getByRole('search'));
    expect(location()).toBe('/app/search?q=%ED%99%88');
    expect(await screen.findByText('"홈" 검색 결과는 준비 중입니다.')).toBeInTheDocument();
    expect(input).toHaveValue('');
  });

  it('사용자 메뉴에 사용자 이름을 표시한다', async () => {
    renderShell('/app/home');
    const button = await screen.findByRole('button', { name: '사용자 메뉴' });
    expect(await within(button).findByText('테스트 사용자')).toBeInTheDocument();
    await act(async () => {
      fireEvent.click(button);
    });
    expect(within(screen.getByRole('region', { name: '사용자 메뉴' })).getByText('tester')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '다른 사용자로 보기' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '로그아웃' }));
    expect(logoutMock).toHaveBeenCalledTimes(1);
  });

  it('admin은 사용자 ID로 가장을 시작할 수 있다', async () => {
    vi.mocked(api.fetchCurrentUser).mockResolvedValue({
      user_name: 'admin',
      name: '관리자',
      roles: ['admin'],
      impersonator: null,
    });
    renderShell('/app/home');
    const button = await screen.findByRole('button', { name: '사용자 메뉴' });
    await within(button).findByText('관리자');
    await act(async () => {
      fireEvent.click(button);
    });
    fireEvent.click(screen.getByRole('button', { name: '다른 사용자로 보기' }));
    fireEvent.change(screen.getByLabelText('가장할 사용자 ID'), { target: { value: 'jdoe' } });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: '가장 시작' }));
    });
    expect(impersonateMock).toHaveBeenCalledWith('jdoe');
  });

  it('가장 중이면 배너와 가장 종료 메뉴를 표시한다', async () => {
    vi.mocked(api.fetchCurrentUser).mockResolvedValue({
      user_name: 'jdoe',
      name: '홍길동',
      roles: ['itil'],
      impersonator: 'admin',
    });
    renderShell('/app/home');
    expect(await screen.findByText('jdoe 사용자로 보는 중 (실제 사용자: admin)')).toBeInTheDocument();
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: '사용자 메뉴' }));
    });
    expect(screen.queryByRole('button', { name: '다른 사용자로 보기' })).not.toBeInTheDocument();
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: '가장 종료' }));
    });
    expect(endImpersonationMock).toHaveBeenCalledTimes(1);
  });
});

describe('라우트', () => {
  it.each(['/app/t_user/not-a-uuid', '/app/Bad-Table/list', '/app/a/b/c', '/elsewhere'])('잘못된 경로는 셸 안의 404: %s', async (path) => {
    renderShell(path);
    expect(await screen.findByRole('heading', { name: '페이지를 찾을 수 없음' })).toBeInTheDocument();
    expect(navigator()).toBeInTheDocument();
  });

  it('새 레코드 자리표시자: 모듈과 같은 URL이면 모듈 제목, 아니면 기본 제목', async () => {
    renderShell('/app/t_user/new');
    expect(await screen.findByRole('heading', { name: '새 사용자' })).toBeInTheDocument();
  });

  it('새 레코드 자리표시자: 뷰 파라미터를 표시한다', async () => {
    renderShell('/app/t_user/new?view=admin');
    expect(await screen.findByRole('heading', { name: 't_user 새 레코드' })).toBeInTheDocument();
    expect(screen.getByText('admin')).toBeInTheDocument();
  });

  it('레코드 폼 자리표시자', async () => {
    renderShell('/app/t_user/0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b');
    expect(await screen.findByRole('heading', { name: 't_user 레코드' })).toBeInTheDocument();
    expect(screen.getByText('0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b')).toBeInTheDocument();
  });
});

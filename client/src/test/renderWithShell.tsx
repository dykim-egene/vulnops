import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { setAccessToken } from '../api/http';
import { ShellProvider } from '../app/shell/ShellContext';
import { authState } from './msw';

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname + location.search}</output>;
}

/**
 * 범용 렌더러 테스트용: 로그인된 토큰 + 셸 상태 + 라우터. MSW 서버는 호출하는 테스트가 띄운다.
 * `routes`의 경로로 시작하고 이동하면 `location()`으로 확인한다.
 */
export function renderWithShell(path: string, routes: { path: string; element: ReactNode }[]) {
  setAccessToken(authState.validToken);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <ShellProvider>
          <Routes>
            {routes.map((r) => (
              <Route key={r.path} path={r.path} element={r.element} />
            ))}
            <Route path="*" element={<p>other page</p>} />
          </Routes>
        </ShellProvider>
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

export const location = () => screen.getByTestId('location').textContent;

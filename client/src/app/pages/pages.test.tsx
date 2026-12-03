import { screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { HomeRedirect } from './pages';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

describe('HomeRedirect', () => {
  it('현재 사용자를 읽지 못해도 로딩에 머물지 않고 기본 홈으로 간다', async () => {
    server.use(http.get('/api/v1/auth/me', () => HttpResponse.json({ status: 500 }, { status: 500 })));
    renderWithShell('/', [{ path: '/', element: <HomeRedirect /> }]);
    await waitFor(() => expect(location()).toBe('/app/home'));
    expect(screen.getByText('other page')).toBeInTheDocument();
  });
});

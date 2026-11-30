import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';

function renderApp() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('App', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('서버 health를 표시한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response(JSON.stringify({ status: 'UP' }), { status: 200 })),
    );
    renderApp();
    expect(screen.getByRole('heading', { name: 'VulnOps' })).toBeInTheDocument();
    expect(await screen.findByText('서버 상태: UP')).toBeInTheDocument();
  });

  it('서버에 연결할 수 없으면 실패를 표시한다', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('network')));
    renderApp();
    expect(await screen.findByText('서버 상태: 연결 실패')).toBeInTheDocument();
  });
});

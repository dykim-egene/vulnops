import { defineConfig, devices } from '@playwright/test';

/**
 * Client Script 샌드박스 PoC (P-08 §8.5, ADR-003). 운영 빌드(`vite build`)를 `vite preview`로 띄우고
 * nginx와 같은 CSP(`config/csp.ts`)를 붙인다. API는 각 테스트가 `context.route`로 모킹한다 (서버 불필요).
 */
const PORT = 4173;

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['github'], ['list']] : 'list',
  use: {
    baseURL: `http://localhost:${PORT}`,
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: `npm run build && npx vite preview --port ${PORT} --strictPort`,
    url: `http://localhost:${PORT}`,
    reuseExistingServer: !process.env.CI,
    timeout: 180_000,
    // 프록시 대상이 없어도 되도록 (요청은 모두 route로 처리)
    env: { VULNOPS_SERVER_URL: 'http://127.0.0.1:9' },
  },
});

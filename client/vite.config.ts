/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { cspPlugin } from './config/csp.ts';

// 개발 서버(하이브리드): /api, /oauth, /actuator는 로컬 bootRun(8080)으로 프록시
const serverTarget = process.env.VULNOPS_SERVER_URL ?? 'http://localhost:8080';

// 고객 주소 검사(P-04 §11)를 위해 nginx처럼 브라우저가 보낸 Host를 그대로 전달한다
const toServer = { target: serverTarget, changeOrigin: false };
const proxy = { '/api': toServer, '/oauth': toServer, '/actuator': toServer };

export default defineConfig({
  plugins: [react(), cspPlugin()],
  // Client Script Worker·Monaco Worker는 모듈 Worker (P-08 §8.1)
  worker: { format: 'es' },
  preview: {
    port: 4173,
    strictPort: true,
    proxy,
  },
  server: {
    port: 5173,
    strictPort: true,
    proxy,
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    // e2e/는 Playwright (npm run e2e)
    include: ['src/**/*.test.{ts,tsx}', 'config/**/*.test.ts'],
    css: false,
  },
});

/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// 개발 서버(하이브리드): /api, /oauth, /actuator는 로컬 bootRun(8080)으로 프록시
const serverTarget = process.env.VULNOPS_SERVER_URL ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': serverTarget,
      '/oauth': serverTarget,
      '/actuator': serverTarget,
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    css: false,
  },
});

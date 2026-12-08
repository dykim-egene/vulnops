import js from '@eslint/js';
import globals from 'globals';
import reactHooks from 'eslint-plugin-react-hooks';
import tseslint from 'typescript-eslint';

export default tseslint.config(
  { ignores: ['dist', 'coverage', 'node_modules'] },
  {
    files: ['**/*.{ts,tsx}'],
    extends: [js.configs.recommended, ...tseslint.configs.strict, reactHooks.configs.flat.recommended],
    languageOptions: {
      ecmaVersion: 2022,
      globals: globals.browser,
    },
    rules: {
      '@typescript-eslint/no-explicit-any': 'error',
      // 메인 스레드 eval 금지 (ADR-003: Client Script는 Worker 샌드박스에서만)
      'no-eval': 'error',
      'no-implied-eval': 'error',
      'no-new-func': 'error',
      // 날짜·시간 표시는 공통 포맷터만 (P-19 §4.1: 테넌트 형식·사용자 TZ)
      'no-restricted-syntax': [
        'error',
        {
          selector: 'CallExpression[callee.property.name=/^toLocale(Date|Time)?String$/]',
          message: 'Use shared/format/datetime.ts to show dates and times.',
        },
        {
          selector: "MemberExpression[object.name='Intl'][property.name='DateTimeFormat']",
          message: 'Use shared/format/datetime.ts to show dates and times.',
        },
      ],
    },
  },
  {
    files: ['src/shared/format/datetime.ts', 'src/**/*.test.{ts,tsx}'],
    rules: { 'no-restricted-syntax': 'off' },
  },
  {
    // Client Script 컴파일은 Worker 전용 파일에서만 (P-08 §8.1, Worker 응답 CSP만 unsafe-eval 허용)
    files: ['src/platform/script/scriptCompiler.ts'],
    rules: { 'no-new-func': 'off' },
  },
  {
    files: ['e2e/**/*.ts', 'playwright.config.ts'],
    languageOptions: { globals: globals.node },
  },
);

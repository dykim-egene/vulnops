/**
 * Client Script·UI Script 컴파일 (P-08 §8.1). **Worker 안에서만 import한다** — 메인 스레드 eval 금지 규칙의 유일한 예외 파일
 * (eslint 설정에서 이 파일만 `no-new-func`·`no-eval` 해제). Worker 응답 CSP가 `'unsafe-eval'`을 허용하고 페이지 CSP는 허용하지 않으므로
 * 메인 스레드에서 실수로 불러도 실행되지 않는다.
 */

export type Handler = (...args: unknown[]) => unknown;

export interface Handlers {
  onLoad?: Handler;
  onChange?: Handler;
  onSubmit?: Handler;
}

/** `new Function` 머리줄이 원본 앞에 붙이는 줄 수 (`function anonymous(form,console,getMessage\n) {\n`) */
export const HEADER_LINES = 2;

/**
 * 스크립트마다 별도 함수 스코프. `form`·`console`·`getMessage`는 인자로 넘긴다 (전역 `form`도 있지만 console은 스크립트별 접두어).
 * 컴파일(구문) 오류는 예외로 던진다.
 */
export function compileClientScript(source: string): (form: unknown, console: unknown, getMessage: unknown) => Handlers {
  const fn = new Function(
    'form',
    'console',
    'getMessage',
    `${source}\n;return {` +
      ` onLoad: typeof onLoad === 'function' ? onLoad : undefined,` +
      ` onChange: typeof onChange === 'function' ? onChange : undefined,` +
      ` onSubmit: typeof onSubmit === 'function' ? onSubmit : undefined };`,
  ) as (form: unknown, console: unknown, getMessage: unknown) => Handlers;
  return (form, console, getMessage) => fn(form, console, getMessage);
}

/** 전역 UI Script: 함수 선언이 Worker 전역에 남도록 간접 eval (P-08 §8.4) */
export function runGlobalScript(source: string): void {
  // eslint-disable-next-line no-eval -- 간접 eval(전역 스코프), Worker 전용
  (0, eval)(source);
}

/** 오류 스택에서 원본 기준 줄·열 (브라우저마다 형식이 달라 찾지 못하면 undefined) */
export function errorPosition(error: unknown, headerLines = HEADER_LINES): { line?: number; column?: number } {
  const stack = error instanceof Error ? (error.stack ?? '') : '';
  const m = /(?:<anonymous>|Function|eval)[^:\n]*:(\d+):(\d+)/.exec(stack);
  if (!m) return {};
  const line = Number(m[1]) - headerLines;
  return line >= 1 ? { line, column: Number(m[2]) } : {};
}

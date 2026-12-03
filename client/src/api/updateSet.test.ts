import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { authState, resetAuthState, server } from '../test/msw';
import { setAccessToken } from './http';
import { exportUpdateSet } from './updateSet';

beforeAll(() => server.listen());
beforeEach(() => {
  resetAuthState();
  setAccessToken(authState.validToken);
});
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

describe('exportUpdateSet', () => {
  it('서버 본문을 다시 직렬화하지 않고 그대로 돌려준다 (숫자 표기가 바뀌면 체크섬이 깨진다)', async () => {
    const body = '{\n  "manifest" : { "checksum" : "abc" },\n  "entries" : [ { "payload" : { "price" : 100.0, "big" : 9007199254740993 } } ]\n}';
    server.use(
      http.get('/api/v1/updateset/s1/export', () => new HttpResponse(body, { headers: { 'Content-Type': 'application/json' } })),
    );
    expect(await exportUpdateSet('s1')).toBe(body);
  });
});

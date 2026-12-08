import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { authState, resetAuthState, server, user } from '../test/msw';
import { setAccessToken } from './http';
import { addBookmark, addHistory, fetchDateSettings } from './navigation';

beforeAll(() => server.listen());
beforeEach(() => {
  resetAuthState();
  setAccessToken(authState.validToken);
});
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-000000000001';

function meWith(timeZone: string | null) {
  server.use(
    http.get('/api/v1/auth/me', () =>
      HttpResponse.json({ result: { user: { ...user, time_zone: timeZone }, tenant: 'demo', roles: [] } }),
    ),
  );
}

function properties(values: Record<string, string>) {
  server.use(
    http.get('/api/v1/table/sys_properties', () =>
      HttpResponse.json({ result: Object.entries(values).map(([name, value]) => ({ name: `vulnops.sys.${name}`, value })) }),
    ),
  );
}

describe('fetchDateSettings', () => {
  it('모르는 시간대·형식은 건너뛰고 기본값을 쓴다', async () => {
    meWith('KST');
    properties({ default_time_zone: 'Seoul', date_format: 'yy-M-d', time_format: '', first_day_of_week: 'friday' });
    expect(await fetchDateSettings()).toEqual({
      timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC',
      dateFormat: 'yyyy-MM-dd',
      timeFormat: 'HH:mm:ss',
      firstDayOfWeek: 'monday',
    });
  });

  it('유효한 사용자 TZ가 먼저, 다음은 속성. 형식은 속성을 따른다', async () => {
    const values = { default_time_zone: 'Europe/Paris', date_format: 'dd/MM/yyyy', time_format: 'hh:mm a', first_day_of_week: 'sunday' };
    meWith('Asia/Seoul');
    properties(values);
    expect(await fetchDateSettings()).toEqual({ timeZone: 'Asia/Seoul', dateFormat: 'dd/MM/yyyy', timeFormat: 'hh:mm a', firstDayOfWeek: 'sunday' });
    meWith(null);
    expect((await fetchDateSettings()).timeZone).toBe('Europe/Paris');
  });
});

describe('addHistory', () => {
  it('범용 리스트·폼 경로일 때만 table_name·document_key를 넣는다', async () => {
    const bodies: unknown[] = [];
    server.use(
      http.post('/api/v1/table/sys_ui_navigator_history', async ({ request }) => {
        bodies.push(await request.json());
        return HttpResponse.json({ result: { sys_id: 'h1' } }, { status: 201 });
      }),
    );
    await addHistory('홈', '/app/home');
    await addHistory('검색', '/app/search?q=x');
    await addHistory('리스트', '/app/c_task/list?query=a%3D1');
    await addHistory('레코드', `/app/c_task/${ID}`);
    const pick = (b: unknown) => {
      const { table_name, document_key } = b as Record<string, string | undefined>;
      return { table_name, document_key };
    };
    expect(bodies.map(pick)).toEqual([
      { table_name: undefined, document_key: undefined },
      { table_name: undefined, document_key: undefined },
      { table_name: 'c_task', document_key: undefined },
      { table_name: 'c_task', document_key: ID },
    ]);
  });
});

describe('제목 길이', () => {
  it('255자를 넘는 제목은 잘라서 저장한다 (title varchar(255))', async () => {
    let title = '';
    server.use(
      http.post('/api/v1/table/sys_ui_bookmark', async ({ request }) => {
        title = ((await request.json()) as { title: string }).title;
        return HttpResponse.json({ result: { sys_id: 'b1' } }, { status: 201 });
      }),
    );
    await addBookmark('가'.repeat(300), '/app/c_task/list');
    expect(title).toHaveLength(255);
    expect(title.endsWith('…')).toBe(true);
  });
});

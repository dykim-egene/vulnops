import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Holiday, HolidayItem } from '../../api/sla';

import { DEFAULT_DATE_SETTINGS, today } from '../../shared/format/datetime';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from '../admin/formExtensions';
import { HolidayCalendarPanel } from './HolidayCalendarPanel';
import { copyFrom, decodeText, holidaysOf, missingYear } from './holidays';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const CAL = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a71';
const YEAR = Number(today(DEFAULT_DATE_SETTINGS).slice(0, 4));
const h = (name: string, start: string, end = start, repeat = false): Holiday => ({
  sys_id: `id-${name}`,
  name,
  start_date: start,
  end_date: end,
  repeat_yearly: repeat,
});

describe('휴일 날짜 계산', () => {
  it('매년 반복은 그해 날짜로, 해를 넘는 연휴는 양쪽 해에, 2월 29일은 윤년에만 나온다', () => {
    const all = [h('연말', '2020-12-31', '2021-01-01', true), h('윤일', '2024-02-29', '2024-02-29', true), h('추석', '2026-09-24', '2026-09-26')];
    expect(holidaysOf(2026, all).map((o) => [o.holiday.name, o.start, o.end])).toEqual([
      ['연말', '2025-12-31', '2026-01-01'],
      ['추석', '2026-09-24', '2026-09-26'],
      ['연말', '2026-12-31', '2027-01-01'],
    ]);
    expect(holidaysOf(2028, all).map((o) => o.holiday.name)).toContain('윤일');
  });

  it('전년도 복사는 반복하지 않는 휴일만 새해 날짜로 옮긴다', () => {
    const copied = copyFrom(2028, [
      h('a', '2028-02-29'),
      h('b', '2028-12-31', '2029-01-01'),
      h('c', '2028-05-05', '2028-05-05', true),
      h('d', '2027-01-01'),
    ]);
    expect(copied.map((x) => [x.name, x.start_date, x.end_date])).toEqual([
      ['a', '2029-02-28', '2029-02-28'],
      ['b', '2029-12-31', '2030-01-01'],
    ]);
  });

  it('11월부터 다음 해 휴일이 없으면 알리고, 매년 반복만 쓰는 달력은 알리지 않는다', () => {
    const dated = [h('a', '2026-09-24')];
    expect(missingYear('2026-10-31', dated)).toBeNull();
    expect(missingYear('2026-11-01', dated)).toBe(2027);
    expect(missingYear('2026-11-01', [])).toBe(2027);
    expect(missingYear('2026-11-01', [h('x', '2020-12-25', '2020-12-25', true)])).toBeNull();
    expect(missingYear('2026-11-01', [...dated, h('b', '2027-02-06')])).toBeNull();
  });

  it('UTF-8과 EUC-KR 파일을 읽는다', () => {
    expect(decodeText(new TextEncoder().encode('설날').buffer as ArrayBuffer)).toBe('설날');
    expect(decodeText(new Uint8Array([0xbc, 0xb3, 0xb3, 0xaf]).buffer)).toBe('설날');
  });
});

describe('휴일 달력 관리 패널', () => {
  let holidays: Holiday[];
  let posted: Record<string, unknown>[];
  let saved: HolidayItem[] | null;
  let affected: number;

  beforeEach(() => {
    holidays = [h('창립일', `${YEAR}-06-10`), h('성탄절', '2020-12-25', '2020-12-25', true), h('지난 휴일', `${YEAR - 1}-03-02`)];
    posted = [];
    saved = null;
    affected = 3;
    server.use(
      http.get('/api/v1/table/sys_holiday', () => HttpResponse.json({ result: holidays }, { headers: { 'X-Total-Count': String(holidays.length) } })),
      http.post('/api/v1/table/sys_holiday', async ({ request }) => {
        posted.push((await request.json()) as Record<string, unknown>);
        return HttpResponse.json({ result: { sys_id: 'new' } }, { status: 201 });
      }),
      http.get(`/api/v1/sla/holiday-calendar/${CAL}/recalculate`, () => HttpResponse.json({ result: { count: affected } })),
      http.post(`/api/v1/sla/holiday-calendar/${CAL}/check`, async ({ request }) => {
        const body = (await request.json()) as { format?: string; content?: string; items?: HolidayItem[] };
        const items = body.items ?? [
          { name: '설날', start_date: '2031-01-23', end_date: '2031-01-23', repeat_yearly: false },
          { name: '겹침', start_date: '2031-06-10', end_date: '2031-06-10', repeat_yearly: false },
        ];
        return HttpResponse.json({
          result: {
            items: items.map((i) => ({
              ...i,
              status: i.name === '겹침' ? 'duplicate' : i.name === '' ? 'error' : 'new',
              message: i.name === '' ? '이름 필요' : undefined,
            })),
            errors: body.format ? [{ line: 4, name: '회의', message: '종일 일정만' }] : [],
          },
        });
      }),
      http.post(`/api/v1/sla/holiday-calendar/${CAL}/holidays`, async ({ request }) => {
        saved = ((await request.json()) as { items: HolidayItem[] }).items;
        return HttpResponse.json({ result: { count: saved.length } });
      }),
    );
  });

  const show = () =>
    renderWithShell('/x', [
      { path: '/x', element: <HolidayCalendarPanel table="sys_holiday_calendar" sysId={CAL} record={{}} onChanged={vi.fn()} /> },
    ]);

  it('달력과 목록에 그해 휴일을 보이고, 날짜를 눌러 추가하며, 방향키로 날짜를 옮긴다', async () => {
    expect(formExtensions('sys_holiday_calendar')).toEqual([HolidayCalendarPanel]);
    show();
    expect(await screen.findByRole('heading', { name: `${YEAR}년 휴일 (2)` })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: `${YEAR}-12-25 성탄절` })).toBeInTheDocument();
    const day = screen.getByRole('button', { name: `${YEAR}-05-04` });
    act(() => day.focus());
    fireEvent.keyDown(day, { key: 'ArrowRight' });
    const next = screen.getByRole('button', { name: `${YEAR}-05-05` });
    expect(next).toHaveFocus();
    fireEvent.click(next);
    const dialog = await screen.findByRole('dialog', { name: '휴일 추가' });
    expect(within(dialog).getByRole('button', { name: '저장' })).toBeDisabled();
    fireEvent.change(within(dialog).getByRole('textbox', { name: '이름' }), { target: { value: '어린이날' } });
    fireEvent.click(within(dialog).getByRole('checkbox'));
    fireEvent.click(within(dialog).getByRole('button', { name: '저장' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(posted).toEqual([{ calendar: CAL, name: '어린이날', start_date: `${YEAR}-05-05`, end_date: `${YEAR}-05-05`, repeat_yearly: true }]);
  });

  it('파일을 검사해 중복은 빼 두고 읽지 못한 항목을 알리며, 고른 것만 저장한다', async () => {
    show();
    const input = await screen.findByLabelText('파일 가져오기…', { selector: 'input' });
    fireEvent.change(input, { target: { files: [new File(['x'], 'a.txt')] } });
    expect(await screen.findByText('.csv 또는 .ics 파일을 고르세요.')).toBeInTheDocument();

    fireEvent.change(input, { target: { files: [new File(['2031-01-23,설날'], '2031.csv')] } });
    const dialog = await screen.findByRole('dialog', { name: '가져올 휴일 확인: 2031.csv' });
    expect(within(dialog).getByText('읽지 못한 항목 1건')).toBeInTheDocument();
    expect(within(dialog).getByText(/회의.*종일 일정만/)).toBeInTheDocument();
    await waitFor(() => expect(within(dialog).getByRole('button', { name: '1건 저장' })).toBeEnabled());
    expect(within(dialog).getByRole('checkbox', { name: '가져오기 2' })).not.toBeChecked();

    // 고치면 다시 검사한다: 이름을 비우면 고를 수 없다
    fireEvent.change(within(dialog).getByRole('textbox', { name: '이름 1' }), { target: { value: '' } });
    expect(await within(dialog).findByText('이름 필요')).toBeInTheDocument();
    expect(within(dialog).getByRole('checkbox', { name: '가져오기 1' })).toBeDisabled();
    fireEvent.click(within(dialog).getByRole('checkbox', { name: '가져오기 2' }));
    fireEvent.click(await within(dialog).findByRole('button', { name: '1건 저장' }));
    expect(await screen.findByText('휴일 1건을 저장했습니다.')).toBeInTheDocument();
    expect(saved?.map((s) => s.name)).toEqual(['겹침']);
  });

  it('전년도 휴일을 새 날짜로 확인시키고, 다시 계산은 건수를 알리고 확인을 받는다', async () => {
    const run = vi.fn();
    server.use(
      http.post(`/api/v1/sla/holiday-calendar/${CAL}/recalculate`, () => {
        run();
        return HttpResponse.json({ result: { count: 3 } });
      }),
    );
    show();
    const copy = await screen.findByRole('button', { name: `${YEAR - 1}년에서 복사…` });
    await waitFor(() => expect(copy).toBeEnabled());
    fireEvent.click(copy);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/음력 휴일/)).toBeInTheDocument();
    expect(within(dialog).getByRole('textbox', { name: '시작일 1' })).toHaveValue(`${YEAR}-03-02`);
    fireEvent.click(within(dialog).getByRole('button', { name: '취소' }));

    const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
    const button = screen.getByRole('button', { name: '진행 중인 SLA 다시 계산 (3)' });
    fireEvent.click(button);
    expect(run).not.toHaveBeenCalled();
    expect(confirm.mock.calls[0]?.[0]).toContain('3건');
    fireEvent.click(button);
    expect(await screen.findByText(/SLA 3건의 다시 계산을 요청했습니다/)).toBeInTheDocument();
  });
});

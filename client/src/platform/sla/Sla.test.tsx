import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { useState } from 'react';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { SlaMeasurement } from '../../api/sla';
import type { FieldValue } from '../../api/table';
import type { FieldInfo } from '../../api/ui';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from '../admin/formExtensions';
import { widgetFor } from '../fields/registry';
import { SlaBar } from './SlaBar';
import { SlaPreviewPanel } from './SlaPreviewPanel';
import { SlaRecordPanel } from './SlaRecordPanel';
import { WorkHoursField } from './WorkHoursField';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a71';
const DOC = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a72';
const pair = (value: string | null, display = value) => ({ value, display_value: display });

const measurement = (over: Partial<SlaMeasurement> = {}): SlaMeasurement => ({
  id: 'm1',
  sla: 's1',
  name: 'P1 resolution',
  kind: 'resolution',
  state: 'running',
  breached: false,
  started_at: '2026-12-16T00:00:00Z',
  target_at: '2026-12-16T04:00:00Z',
  elapsed_seconds: 6600,
  remaining_seconds: 7800,
  percent: 45,
  ...over,
});

function showBar(records: SlaMeasurement[]) {
  server.use(http.get('/api/v1/sla/record/:table/:id', () => HttpResponse.json({ result: { records } })));
  renderWithShell('/x', [{ path: '/x', element: <SlaBar table="c_incident" sysId={DOC} /> }]);
}

describe('업무 폼의 SLA 영역', () => {
  it('급한 측정부터 남은 시간·기한·진행 막대를 보이고, 초과와 정지는 글자로도 알리며, 끝난 측정은 접어 둔다', async () => {
    showBar([
      measurement(),
      measurement({ id: 'm2', name: 'Response', remaining_seconds: -600, percent: 104, breached: true }),
      measurement({ id: 'm3', name: 'Waiting', state: 'paused', target_at: undefined, remaining_seconds: 36000, percent: 10 }),
      measurement({ id: 'm4', name: 'Old', state: 'completed', breached: true, ended_at: '2026-12-15T00:00:00Z', elapsed_seconds: 30 }),
    ]);
    const bar = await screen.findByRole('region', { name: 'SLA' });
    const items = within(bar).getAllByRole('listitem');
    expect(items[0]).toHaveTextContent('Response');
    expect(items[0]).toHaveTextContent('10분 초과');
    expect(within(items[0] as HTMLElement).getByRole('progressbar')).toHaveAttribute('value', '100');
    expect(items[1]).toHaveTextContent('2시간 10분 남음');
    expect(items[1]).toHaveTextContent(/기한 .*2026/);
    expect(items[2]).toHaveTextContent('일시정지, 10시간 남음');
    expect(items[2]).not.toHaveTextContent('기한 ');
    expect(within(bar).getByText('끝난 측정 (1)').closest('details')).not.toHaveAttribute('open');
    expect(within(bar).getByText('기한 초과 완료')).toBeInTheDocument();
    expect(within(bar).getByText('1분 미만 소요')).toBeInTheDocument();
  });

  it('측정이 없으면 아무것도 보이지 않고, 읽지 못하면 알린다', async () => {
    const asked = vi.fn();
    server.use(
      http.get('/api/v1/sla/record/:table/:id', () => {
        asked();
        return HttpResponse.json({ result: { records: [] } });
      }),
    );
    const { unmount } = renderWithShell('/x', [{ path: '/x', element: <SlaBar table="c_incident" sysId={DOC} /> }]);
    await waitFor(() => expect(asked).toHaveBeenCalled());
    expect(screen.queryByRole('region', { name: 'SLA' })).not.toBeInTheDocument();
    unmount();
    server.use(http.get('/api/v1/sla/record/:table/:id', () => HttpResponse.json({ error: { code: 'FORBIDDEN', message: 'x' } }, { status: 403 })));
    renderWithShell('/x', [{ path: '/x', element: <SlaBar table="c_incident" sysId={ID} /> }]);
    expect(await screen.findByText('SLA를 불러오지 못했습니다.')).toBeInTheDocument();
  });
});

const info: FieldInfo = {
  label: 'Working hours',
  type: 'json',
  mandatory: true,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: { widget: 'work_hours' },
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

function Hours({ initial, readOnly = false, seen }: { initial: FieldValue; readOnly?: boolean; seen: (v: FieldValue) => void }) {
  const [value, setValue] = useState(initial);
  return (
    <WorkHoursField
      id="h"
      name="hours"
      info={info}
      value={value}
      display=""
      readOnly={readOnly}
      mandatory
      invalid={false}
      values={{}}
      dates={DEFAULT_DATE_SETTINGS}
      onChange={(v) => {
        seen(v);
        setValue(v);
      }}
    />
  );
}

describe('업무 시간 입력', () => {
  it('요일에 구간을 넣고 시각을 정리하고 평일에 복사하며, 모두 지우면 빈 값이 된다', async () => {
    expect(widgetFor(info)).toBe(WorkHoursField);
    const seen = vi.fn();
    renderWithShell('/x', [{ path: '/x', element: <Hours initial={null} seen={seen} /> }]);
    fireEvent.click(await screen.findByRole('button', { name: '월요일 시간 추가' }));
    expect(JSON.parse(seen.mock.lastCall?.[0] as string)).toEqual({ mon: [['09:00', '18:00']] });

    const from = screen.getByRole('textbox', { name: '월요일 시작' });
    fireEvent.change(from, { target: { value: '8:30' } });
    fireEvent.blur(from);
    expect(from).toHaveValue('08:30');

    fireEvent.change(screen.getByRole('combobox', { name: '월요일 시간 복사' }), { target: { value: 'weekdays' } });
    const all = JSON.parse(seen.mock.lastCall?.[0] as string) as Record<string, unknown>;
    expect(Object.keys(all)).toEqual(['mon', 'tue', 'wed', 'thu', 'fri']);
    expect(all.fri).toEqual([['08:30', '18:00']]);

    for (const day of ['월', '화', '수', '목', '금']) fireEvent.click(screen.getByRole('button', { name: `${day}요일 시간 삭제` }));
    expect(seen).toHaveBeenLastCalledWith(null);
  });

  it('저장된 값을 요일별로 보이고 읽기 전용이면 입력이 없다', async () => {
    renderWithShell('/x', [
      {
        path: '/x',
        element: (
          <Hours
            readOnly
            seen={vi.fn()}
            initial={
              {
                mon: [
                  ['09:00', '12:00'],
                  ['13:00', '24:00'],
                ],
              } as unknown as FieldValue
            }
          />
        ),
      },
    ]);
    expect(await screen.findByText('13:00–24:00')).toBeInTheDocument();
    expect(screen.getAllByText('업무 없음')).toHaveLength(6);
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });
});

describe('SLA 관리 패널', () => {
  it('저장한 정의로 기한과 기준점 시각을 미리 보고, 날짜 필드 방식에서는 보이지 않는다', async () => {
    expect(formExtensions('sys_sla')).toEqual([SlaPreviewPanel]);
    let sent: unknown;
    server.use(
      http.post('/api/v1/sla/preview', async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ result: { target_at: '2031-01-02T03:00:00Z', points: [{ percent: 50, at: '2030-06-01T00:00:00Z' }] } });
      }),
    );
    const record = { target_type: pair('duration'), duration_minutes: pair('240'), calendar: pair('c1', 'Korea'), thresholds: pair('50') };
    const { unmount } = renderWithShell('/x', [
      { path: '/x', element: <SlaPreviewPanel table="sys_sla" sysId={ID} record={record} onChanged={vi.fn()} /> },
    ]);
    fireEvent.click(await screen.findByRole('button', { name: '계산' }));
    expect(await screen.findByText(/2031/)).toBeInTheDocument();
    expect(screen.getByText(/2030/)).toBeInTheDocument();
    expect(sent).toMatchObject({ duration_minutes: 240, calendar: 'c1', thresholds: '50' });
    unmount();
    renderWithShell('/x', [
      { path: '/x', element: <SlaPreviewPanel table="sys_sla" sysId={ID} record={{ ...record, target_type: pair('field') }} onChanged={vi.fn()} /> },
    ]);
    expect(screen.queryByRole('button', { name: '계산' })).not.toBeInTheDocument();
  });

  it('진행 중인 측정만 확인을 받아 다시 계산하고, 대상 레코드로 가는 링크를 둔다', async () => {
    expect(formExtensions('sys_sla_record')).toEqual([SlaRecordPanel]);
    const called = vi.fn();
    server.use(
      http.post(`/api/v1/sla/record/${ID}/recalculate`, () => {
        called();
        return HttpResponse.json({ result: measurement() });
      }),
    );
    const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
    const onChanged = vi.fn();
    const panel = (state: string) => (
      <SlaRecordPanel
        table="sys_sla_record"
        sysId={ID}
        record={{ state: pair(state), table_name: pair('c_incident'), document: pair(DOC) }}
        onChanged={onChanged}
      />
    );
    const { unmount } = renderWithShell('/x', [{ path: '/x', element: panel('running') }]);
    expect(await screen.findByRole('link', { name: '측정한 레코드 열기' })).toHaveAttribute('href', `/app/c_incident/${DOC}`);
    const button = screen.getByRole('button', { name: '다시 계산' });
    fireEvent.click(button);
    expect(called).not.toHaveBeenCalled();
    fireEvent.click(button);
    await waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(confirm).toHaveBeenCalledTimes(2);
    unmount();
    renderWithShell('/x', [{ path: '/x', element: panel('completed') }]);
    await screen.findByRole('link', { name: '측정한 레코드 열기' });
    expect(screen.queryByRole('button', { name: '다시 계산' })).not.toBeInTheDocument();
  });
});

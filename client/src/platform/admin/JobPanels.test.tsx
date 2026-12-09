import { fireEvent, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from './formExtensions';
import { JobPanel } from './JobPanel';
import { ScheduledJobPanel } from './ScheduledJobPanel';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a71';
const RUN = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a72';
const pair = (value: string | null, display = value) => ({ value, display_value: display });

function renderJob(state: string, group: string | null = null) {
  const onChanged = vi.fn();
  renderWithShell('/x', [
    {
      path: '/x',
      element: <JobPanel table="sys_job" sysId={ID} record={{ state: pair(state), group_key: pair(group) }} onChanged={onChanged} />,
    },
  ]);
  return onChanged;
}

describe('작업 큐 패널', () => {
  it('플랫폼 테이블에만 등록된다', () => {
    expect(formExtensions('sys_job')).toHaveLength(1);
    expect(formExtensions('sysauto_script')).toHaveLength(1);
    expect(formExtensions('x_vuln_finding')).toHaveLength(0);
  });

  it('확인이 필요한 작업은 중복될 수 있다고 알리고 다시 실행한다', async () => {
    const called = vi.fn();
    server.use(
      http.post(`/api/v1/jobs/${ID}/retry`, () => {
        called();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
    const onChanged = renderJob('needs_check');
    const button = await screen.findByRole('button', { name: '다시 실행' });
    fireEvent.click(button);
    expect(confirm.mock.calls[0]?.[0]).toContain('중복될 수 있습니다');
    expect(called).not.toHaveBeenCalled();
    fireEvent.click(button);
    await waitFor(() => expect(onChanged).toHaveBeenCalledOnce());
    expect(called).toHaveBeenCalledOnce();
  });

  it('상태에 맞는 동작만 보여 준다', async () => {
    renderJob('failed', `schedule:${ID}`);
    expect(await screen.findByText('현재 상태에서 할 수 있는 동작이 없습니다.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '다시 실행' })).toBeNull();
  });

  it('대기 중인 작업을 취소하고 서버 오류를 보여 준다', async () => {
    server.use(
      http.post(`/api/v1/jobs/${ID}/cancel`, () =>
        HttpResponse.json({ title: 'Conflict', status: 409, detail: '대기 중인 작업만 취소할 수 있습니다', code: 'JOB_STATE' }, { status: 409 }),
      ),
    );
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const onChanged = renderJob('ready');
    fireEvent.click(await screen.findByRole('button', { name: '작업 취소' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('대기 중인 작업만 취소할 수 있습니다');
    expect(onChanged).not.toHaveBeenCalled();
  });
});

describe('예약 작업 패널', () => {
  it('다음 실행 시각과 최근 실행을 보여 주고 지금 실행한다', async () => {
    let query = '';
    const called = vi.fn();
    server.use(
      http.get('/api/v1/table/sys_job', ({ request }) => {
        query = new URL(request.url).searchParams.get('query') ?? '';
        return HttpResponse.json({ result: [{ state: pair('ready', '대기'), run_at: pair('2030-01-01T18:00:00Z') }] });
      }),
      http.get('/api/v1/table/sysauto_run', () =>
        HttpResponse.json({
          result: [
            {
              sys_id: pair(RUN),
              state: pair('error', '오류'),
              started_at: pair('2029-12-31T18:00:00Z'),
              finished_at: pair('2029-12-31T18:00:01Z'),
              error: pair('boom'),
            },
          ],
        }),
      ),
      http.post(`/api/v1/jobs/scheduled/${ID}/run`, () => {
        called();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
    renderWithShell('/x', [
      {
        path: '/x',
        element: <ScheduledJobPanel table="sysauto_script" sysId={ID} record={{ run_as: pair('batch') }} onChanged={vi.fn()} />,
      },
    ]);
    expect(await screen.findByText(/^다음 실행: .*2030/)).toBeInTheDocument();
    expect(query).toContain(`group_key=schedule:${ID}`);
    expect(await screen.findByText('boom')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '지금 실행' }));
    expect(confirm.mock.calls[0]?.[0]).toContain('batch');
    expect(await screen.findByText(/실행을 요청했습니다/)).toBeInTheDocument();
    expect(called).toHaveBeenCalledOnce();
  });
});

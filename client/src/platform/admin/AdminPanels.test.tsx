import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { DisplayRecord } from '../../api/table';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { VersionsTab } from '../form/VersionsTab';
import { BackgroundScriptPage } from './BackgroundScriptPage';
import { formExtensions } from './formExtensions';
import { ImportPage } from './ImportPage';
import { RemoteUpdateSetPanel } from './RemoteUpdateSetPanel';
import { ScriptUsagesPanel } from './ScriptUsagesPanel';
import { TableFieldsPanel } from './TableFieldsPanel';
import { UpdateSetPanel } from './UpdateSetPanel';

// Monaco는 jsdom에서 불러오지 않는다 → textarea 대체 입력
vi.mock('../script/monaco/loadMonaco', () => ({ loadMonaco: () => Promise.reject(new Error('no monaco in jsdom')) }));

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const SET = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b';
const REMOTE = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5c';
const ENTRY = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5d';
const rec = (values: Record<string, string>): DisplayRecord =>
  Object.fromEntries(Object.entries(values).map(([k, v]) => [k, { value: v, display_value: v }]));
const list = <T,>(rows: T[]) => HttpResponse.json({ result: rows }, { headers: { 'X-Total-Count': String(rows.length) } });
const me = (roles: string[]) =>
  http.get('/api/v1/auth/me', () =>
    HttpResponse.json({ result: { user: { sys_id: 'u1', user_name: 'admin', name: '관리자', time_zone: 'UTC', language: null }, tenant: 'demo', roles } }),
  );

describe('폼 확장 레지스트리', () => {
  it('플랫폼 sys_ 테이블에만 패널이 있다', () => {
    expect(formExtensions('sys_update_set')).toHaveLength(1);
    expect(formExtensions('sys_remote_update_set')).toHaveLength(1);
    expect(formExtensions('sys_script_include')).toHaveLength(1);
    expect(formExtensions('sys_db_object')).toHaveLength(1);
    expect(formExtensions('x_vuln_finding')).toHaveLength(0);
    expect(formExtensions('sys_user')).toHaveLength(0);
    expect(formExtensions('toString')).toHaveLength(0);
  });

  it('테이블 폼의 디자이너 링크는 sys_db_object가 아닌 그 테이블을 가리키고, 이름으로 구분된다', async () => {
    // 내장 목록(sys_dictionary·sys_choice)은 이 테스트의 관심 밖 → 빈 응답
    server.use(http.get('/api/v1/*', () => HttpResponse.json({ result: [] })));
    renderWithShell('/x', [{ path: '/x', element: <TableFieldsPanel table="sys_db_object" sysId={SET} record={rec({ name: 'c_demo' })} onChanged={vi.fn()} /> }]);
    const link = await screen.findByRole('link', { name: '이 테이블(c_demo)의 폼 디자인' });
    expect(link).toHaveAttribute('href', '/app/form-designer?table=c_demo');
  });
});

describe('Update Set 상세', () => {
  it('진행 중이면 [완료], 엔트리 diff는 이전 버전 payload ↔ 엔트리', async () => {
    let completed = false;
    const onChanged = vi.fn();
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    server.use(
      http.get('/api/v1/table/sys_update_entry', ({ request }) => {
        expect(new URL(request.url).searchParams.get('query')).toBe(`update_set=${SET}^ORDERBYsequence`);
        return list([
          { sys_id: ENTRY, name: 'sys_script_abc', table_name: 'sys_script', target_sys_id: 't1', action: 'INSERT_OR_UPDATE', payload: { name: 'br', script: 'new()' }, sys_updated_by: 'admin', sys_created_on: '2026-12-03T05:00:00Z' },
        ]);
      }),
      http.get('/api/v1/table/sys_update_version', ({ request }) => {
        expect(new URL(request.url).searchParams.get('query')).toBe(
          `table_name=sys_script^target_sys_id=t1^source!=${SET}^ORsourceISEMPTY^sys_created_on<2026-12-03T05:00:00Z^ORDERBYDESCsys_created_on`,
        );
        return list([{ payload: '{"name":"br","script":"old()"}' }]);
      }),
      http.post(`/api/v1/updateset/${SET}/complete`, () => {
        completed = true;
        return HttpResponse.json({ result: { sysId: SET } });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: <UpdateSetPanel table="sys_update_set" sysId={SET} record={rec({ state: 'in_progress', name: 'A' })} onChanged={onChanged} /> }]);
    expect(screen.queryByRole('button', { name: 'Export' })).not.toBeInTheDocument();
    fireEvent.click(await screen.findByRole('button', { name: '변경 내용' }));
    const diff = await screen.findByRole('table', { name: '' });
    expect(await within(diff).findByText('old()')).toBeInTheDocument();
    expect(within(diff).getByText('new()')).toBeInTheDocument();
    expect(within(diff).queryByText('br')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '완료' }));
    await waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(completed).toBe(true);
  });

  it('완료된 세트는 [Export]로 패키지 파일을 내려받는다', async () => {
    const created = vi.fn(() => 'blob:x');
    const revoked = vi.fn();
    Object.assign(URL, { createObjectURL: created, revokeObjectURL: revoked });
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    server.use(
      http.get('/api/v1/table/sys_update_entry', () => list([])),
      http.get(`/api/v1/updateset/${SET}/export`, () => HttpResponse.json({ manifest: { name: 'A' }, entries: [] })),
    );
    renderWithShell('/x', [{ path: '/x', element: <UpdateSetPanel table="sys_update_set" sysId={SET} record={rec({ state: 'complete', name: 'A set' })} onChanged={vi.fn()} /> }]);
    expect(await screen.findByText('기록된 변경이 없습니다.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Export' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(revoked).toHaveBeenCalledWith('blob:x');
  });
});

describe('원격 Update Set', () => {
  it('문제 해결을 모두 고르면 Commit이 켜지고, 해결 불가 error가 있으면 꺼진다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    let resolution: string | null = null;
    let committed = false;
    server.use(
      http.get('/api/v1/table/sys_update_preview_problem', () =>
        list([
          { sys_id: 'p1', type: 'warning', code: 'TARGET_CHANGED', description: '대상이 먼저 바뀜', allowed_resolutions: 'accept,skip', resolution },
        ]),
      ),
      http.patch(`/api/v1/updateset/remote/${REMOTE}/problems/p1`, async ({ request }) => {
        resolution = ((await request.json()) as { resolution: string }).resolution;
        return HttpResponse.json({ result: {} });
      }),
      http.post(`/api/v1/updateset/remote/${REMOTE}/commit`, () => {
        committed = true;
        return HttpResponse.json({ result: { sysId: REMOTE, state: 'committed', problems: [] } });
      }),
    );
    const onChanged = vi.fn();
    renderWithShell('/x', [{ path: '/x', element: <RemoteUpdateSetPanel table="sys_remote_update_set" sysId={REMOTE} record={rec({ state: 'previewed' })} onChanged={onChanged} /> }]);
    const commit = await screen.findByRole('button', { name: 'Commit' });
    await screen.findByText('대상이 먼저 바뀜');
    expect(commit).toBeDisabled();
    fireEvent.change(screen.getByLabelText('TARGET_CHANGED 해결 방법'), { target: { value: 'skip' } });
    await waitFor(() => expect(commit).toBeEnabled());
    expect(resolution).toBe('skip');
    fireEvent.click(commit);
    await waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(committed).toBe(true);
    expect(screen.getByText('적용했습니다')).toBeInTheDocument();
  });

  it('해결 불가 error는 Commit을 막고, committed 세트는 [Back out]만 있다', async () => {
    server.use(
      http.get('/api/v1/table/sys_update_preview_problem', () =>
        list([{ sys_id: 'p1', type: 'error', code: 'CHECKSUM_MISMATCH', description: '변조', allowed_resolutions: '', resolution: null }]),
      ),
    );
    const { unmount } = renderWithShell('/x', [
      { path: '/x', element: <RemoteUpdateSetPanel table="sys_remote_update_set" sysId={REMOTE} record={rec({ state: 'previewed' })} onChanged={vi.fn()} /> },
    ]);
    expect(await screen.findByText('해결 불가')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Commit' })).toBeDisabled();
    unmount();

    let backedOut = false;
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    server.use(
      http.post(`/api/v1/updateset/remote/${REMOTE}/backout`, () => {
        backedOut = true;
        return HttpResponse.json({ result: { sysId: REMOTE, state: 'backed_out', problems: [] } });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: <RemoteUpdateSetPanel table="sys_remote_update_set" sysId={REMOTE} record={rec({ state: 'committed' })} onChanged={vi.fn()} /> }]);
    expect(screen.queryByRole('button', { name: 'Commit' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Back out' }));
    await waitFor(() => expect(backedOut).toBe(true));
  });
});

describe('가져오기·Include 사용처·백그라운드 스크립트', () => {
  it('가져오기: .json 파일 → 원격 세트 폼으로 이동, 크기·확장자는 먼저 거른다', async () => {
    let body = '';
    server.use(
      http.post('/api/v1/updateset/import', async ({ request }) => {
        body = await request.text();
        return HttpResponse.json({ result: { sysId: REMOTE, state: 'loaded', problems: [] } }, { status: 201 });
      }),
    );
    renderWithShell('/app/updateset-import', [{ path: '/app/updateset-import', element: <ImportPage /> }]);
    const input = screen.getByLabelText('파일');
    fireEvent.change(input, { target: { files: [new File(['x'], 'a.txt')] } });
    fireEvent.click(screen.getByRole('button', { name: '가져오기' }));
    expect(await screen.findByText('.json 파일만 가져올 수 있습니다')).toBeInTheDocument();

    fireEvent.change(input, { target: { files: [new File(['{"manifest":{}}'], 'set.json', { type: 'application/json' })] } });
    fireEvent.click(screen.getByRole('button', { name: '가져오기' }));
    await waitFor(() => expect(location()).toBe(`/app/sys_remote_update_set/${REMOTE}`));
    expect(body).toBe('{"manifest":{}}');
  });

  it('Include 사용처를 링크로 보여 주고 동적 이름 한계를 안내한다', async () => {
    server.use(
      http.get('/api/v1/script/usages', ({ request }) => {
        expect(new URL(request.url).searchParams.get('api_name')).toBe('global.Util');
        return HttpResponse.json({
          result: {
            usages: [
              { table: 'sys_script', sys_id: SET, name: 'BR 하나' },
              { table: 'javascript:alert(1)', sys_id: 'x', name: '나쁜 값' },
            ],
            truncated: false,
          },
        });
      }),
    );
    renderWithShell('/x', [{ path: '/x', element: <ScriptUsagesPanel table="sys_script_include" sysId={SET} record={rec({ api_name: 'global.Util' })} onChanged={vi.fn()} /> }]);
    expect(await screen.findByRole('link', { name: 'BR 하나' })).toHaveAttribute('href', `/app/sys_script/${SET}`);
    expect(screen.queryByText('나쁜 값')).not.toBeInTheDocument();
    expect(screen.getByText(/동적으로 만드는 호출은 찾지 못합니다/)).toBeInTheDocument();
  });

  it('백그라운드 스크립트: admin만, 결과·로그를 텍스트로 표시', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    server.use(
      me(['admin']),
      http.post('/api/v1/script/background', async ({ request }) => {
        expect(await request.json()).toEqual({ script: "gs.info('hi'); 1 + 1" });
        return HttpResponse.json({ result: { result: '2', error: null, line: null, logs: [{ level: 'info', source: 'bg', message: '<b>hi</b>' }], durationMs: 5 } });
      }),
    );
    renderWithShell('/app/script-background', [{ path: '/app/script-background', element: <BackgroundScriptPage /> }]);
    // Monaco 로드 실패 후 대체 textarea가 다시 그려지므로 값이 남을 때까지 입력한다
    await waitFor(() => {
      fireEvent.change(screen.getByLabelText('스크립트'), { target: { value: "gs.info('hi'); 1 + 1" } });
      expect(screen.getByLabelText('스크립트')).toHaveValue("gs.info('hi'); 1 + 1");
    });
    await waitFor(() => expect(screen.getByRole('button', { name: '실행' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '실행' }));
    expect(await screen.findByText('2')).toBeInTheDocument();
    expect(screen.getByText('[info] <b>hi</b>')).toBeInTheDocument();
  });

  it('백그라운드 스크립트: admin이 아니면 권한 없음', async () => {
    server.use(me(['script_admin']));
    renderWithShell('/app/script-background', [{ path: '/app/script-background', element: <BackgroundScriptPage /> }]);
    expect(await screen.findByText('권한이 없습니다')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '실행' })).not.toBeInTheDocument();
  });
});

describe('버전 탭', () => {
  it('선택 버전 ↔ 현재 diff, 복원 후 다시 불러온다', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    let restored: unknown = null;
    server.use(
      me(['admin']),
      http.get('/api/v1/updateset/versions/sys_script/:id', () =>
        HttpResponse.json({
          result: [
            { sysId: 'v2', action: 'INSERT_OR_UPDATE', createdOn: '2026-12-02T00:00:00Z', createdBy: 'admin', updateSet: SET, remoteUpdateSet: null },
            { sysId: 'v1', action: 'INSERT_OR_UPDATE', createdOn: '2026-12-01T00:00:00Z', createdBy: 'dev', updateSet: SET, remoteUpdateSet: null },
          ],
        }),
      ),
      http.get('/api/v1/updateset/versions/sys_script/:id/diff', ({ request }) => {
        expect(new URL(request.url).searchParams.get('from')).toBe('v1');
        return HttpResponse.json({ result: { from: 'v1', to: 'current', changes: [{ field: 'script', from: 'old()', to: 'new()' }] } });
      }),
      http.post('/api/v1/updateset/versions/sys_script/:id/restore', async ({ request }) => {
        restored = await request.json();
        return HttpResponse.json({ result: { sysId: SET, modCount: 3 } });
      }),
    );
    const onRestored = vi.fn();
    renderWithShell('/x', [{ path: '/x', element: <VersionsTab table="sys_script" sysId={SET} onRestored={onRestored} /> }]);
    const items = await screen.findAllByRole('listitem');
    expect(items).toHaveLength(2);
    const older = items[1] as HTMLElement;
    fireEvent.click(within(older).getByRole('button', { name: '현재와 비교' }));
    expect(await screen.findByText('old()')).toBeInTheDocument();
    expect(screen.getByText('new()')).toBeInTheDocument();
    fireEvent.click(within(older).getByRole('button', { name: '이 버전으로 복원' }));
    await waitFor(() => expect(onRestored).toHaveBeenCalled());
    expect(restored).toEqual({ versionId: 'v1' });
  });
});

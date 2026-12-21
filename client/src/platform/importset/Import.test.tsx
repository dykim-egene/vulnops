import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ImportRow, ImportSet, Preview } from '../../api/importSet';
import type { FieldInfo } from '../../api/ui';
import { server } from '../../test/msw';
import { location, renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from '../admin/formExtensions';
import { DataImportPage } from './DataImportPage';
import { ImportSetPanel } from './ImportSetPanel';
import { MappingPanel, mappableFields, suggestColumn, type MappableField } from './MappingPanel';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());

const SET = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a01';
const SOURCE = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a02';
const MAP = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a03';

const importSet = (patch: Partial<ImportSet> = {}): ImportSet => ({
  sys_id: SET,
  number: 'IMP0001001',
  source: { api_name: 'global.scan', name: 'Scan' },
  file_name: 'scan.csv',
  file_size: 20,
  state: 'loaded',
  requested_by: 'u1',
  loaded_at: '2026-12-17T00:00:00Z',
  started_at: null,
  finished_at: null,
  total_rows: 2,
  inserted: 0,
  updated: 0,
  unchanged: 0,
  skipped: 0,
  errors: 0,
  error: null,
  pending_rows: 2,
  ...patch,
});

const row = (n: number, patch: Partial<ImportRow> = {}): ImportRow => ({
  sequence: n,
  row_number: n,
  data: { host: `web-${n}`, cve: `CVE-${n}` },
  state: 'pending',
  results: null,
  error: null,
  ...patch,
});

describe('데이터 가져오기 화면', () => {
  let current: ImportSet;
  let uploaded: { type: string | null; name: string | null; body: string } | null;
  let runs: unknown[];

  beforeEach(() => {
    current = importSet();
    uploaded = null;
    runs = [];
    server.use(
      http.get('/api/v1/import/sources', () =>
        HttpResponse.json({ result: [{ api_name: 'global.scan', name: 'Scan', description: '스캐너 결과', format: 'csv' }] }),
      ),
      http.post('/api/v1/import/sources/global.scan/sets', async ({ request }) => {
        uploaded = {
          type: request.headers.get('Content-Type'),
          name: new URL(request.url).searchParams.get('file_name'),
          body: await request.text(),
        };
        return HttpResponse.json({ result: current }, { status: 201 });
      }),
      http.get(`/api/v1/import/sets/${SET}`, () => HttpResponse.json({ result: current })),
      http.get(`/api/v1/import/sets/${SET}/rows`, () =>
        HttpResponse.json({
          result:
            current.state === 'loaded'
              ? { total: 2, rows: [row(1), row(2)] }
              : {
                  total: 2,
                  rows: [
                    row(1, { state: 'done', results: [{ map: MAP, name: 'Assets', table: 'c_asset', action: 'insert', sys_id: 'a1' }] }),
                    row(2, { state: 'error', results: [], error: 'cve 값이 올바르지 않습니다' }),
                  ],
                },
        }),
      ),
      http.post(`/api/v1/import/sets/${SET}/preview`, () => {
        const preview: Preview = {
          rows: [
            {
              sequence: 1,
              row_number: 1,
              state: 'done',
              error: null,
              maps: [{ map: MAP, name: 'Assets', table: 'c_asset', action: 'update', sys_id: 'a1', changes: { owner: { old: 'kim', new: 'lee' } } }],
            },
          ],
          timed_out: false,
          effects: [],
        };
        return HttpResponse.json({ result: preview });
      }),
      http.post(`/api/v1/import/sets/${SET}/run`, async ({ request }) => {
        runs.push(await request.json());
        current = importSet({ state: 'running', pending_rows: 1 });
        return HttpResponse.json({ result: current }, { status: 202 });
      }),
    );
  });

  const show = (path = '/app/data-import') => renderWithShell(path, [{ path: '/app/data-import', element: <DataImportPage /> }]);

  it('정의와 파일을 골라 본문으로 올리고, 읽은 행을 보여 준 뒤 미리 실행과 실행으로 진행률·결과를 보인다', async () => {
    show();
    fireEvent.change(await screen.findByLabelText('가져오기 정의'), { target: { value: 'global.scan' } });
    expect(screen.getByText('스캐너 결과')).toBeInTheDocument();
    const file = new File(['host,cve\nweb-1,CVE-1\n'], '스캔 결과.csv', { type: 'text/csv' });
    fireEvent.change(screen.getByLabelText(/파일을 끌어다 놓거나/), { target: { files: [file] } });
    fireEvent.click(screen.getByRole('button', { name: '올리기' }));

    expect(await screen.findByText('IMP0001001')).toBeInTheDocument();
    expect(uploaded).toEqual({ type: 'application/octet-stream', name: '스캔 결과.csv', body: 'host,cve\nweb-1,CVE-1\n' });
    expect(location()).toBe(`/app/data-import?set=${SET}`);
    expect(await screen.findByText('web-2')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '미리 실행' }));
    const preview = await screen.findByRole('region', { name: '미리 실행 결과' });
    expect(within(preview).getByText('owner: kim → lee')).toBeInTheDocument();
    // 롤백된 레코드라 링크가 없다
    expect(within(preview).queryByRole('link')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '실행' }));
    expect(await screen.findByRole('progressbar', { name: '진행률' })).toHaveValue(50);
    expect(runs).toEqual([{}]);
    expect(screen.getByRole('button', { name: '취소' })).toBeInTheDocument();

    current = importSet({ state: 'completed_with_errors', pending_rows: 0, inserted: 1, errors: 1 });
    expect(await screen.findByText('오류가 있는 완료', {}, { timeout: 4000 })).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: '생성' })).toHaveAttribute('href', '/app/c_asset/a1');
    expect(screen.getByText('cve 값이 올바르지 않습니다')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '실패한 행 다시 실행' }));
    await waitFor(() => expect(runs).toEqual([{}, { only: 'error' }]));
  });

  it('쓸 수 있는 정의가 없으면 알린다', async () => {
    server.use(http.get('/api/v1/import/sources', () => HttpResponse.json({ result: [] })));
    show();
    expect(await screen.findByText(/쓸 수 있는 가져오기 정의가 없습니다/)).toBeInTheDocument();
  });
});

describe('가져오기 이력 결과 패널', () => {
  it('실행 중이면 취소할 수 있고, 취소하면 폼을 다시 읽는다', async () => {
    let state: ImportSet = importSet({ state: 'running', pending_rows: 1 });
    server.use(
      http.get(`/api/v1/import/sets/${SET}`, () => HttpResponse.json({ result: state })),
      http.get(`/api/v1/import/sets/${SET}/rows`, () => HttpResponse.json({ result: { total: 0, rows: [] } })),
      http.post(`/api/v1/import/sets/${SET}/cancel`, () => {
        state = importSet({ state: 'cancelled', pending_rows: 1 });
        return HttpResponse.json({ result: state });
      }),
    );
    expect(formExtensions('sys_import_set')).toEqual([ImportSetPanel]);
    const onChanged = vi.fn();
    renderWithShell('/x', [{ path: '/x', element: <ImportSetPanel table="sys_import_set" sysId={SET} record={{}} values={{}} onChanged={onChanged} /> }]);
    expect(await screen.findByText('화면을 닫아도 가져오기는 계속 실행됩니다.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '미리 실행' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '취소' }));
    expect(await screen.findByRole('button', { name: '이어서 실행' })).toBeInTheDocument();
    expect(onChanged).toHaveBeenCalled();
  });
});

describe('매핑 편집', () => {
  const field = (label: string, patch: Partial<FieldInfo> = {}): FieldInfo => ({
    label,
    type: 'string',
    mandatory: false,
    read_only: false,
    max_length: 100,
    choices: null,
    reference: null,
    reference_display: null,
    attributes: {},
    default_value: null,
    auto_number: false,
    can_read: true,
    can_write: true,
    ...patch,
  });

  it('시스템·읽기 전용·비밀 필드는 빼고, 이름이나 표시 이름이 같은 컬럼을 제안한다', () => {
    const fields = mappableFields({
      host_name: field('Host name'),
      ip: field('IP address'),
      sys_id: field('Sys ID'),
      locked: field('Locked', { read_only: true }),
      secret: field('Secret', { type: 'password2' }),
    });
    expect(fields.map((f) => f.element)).toEqual(['host_name', 'ip']);
    const [host, ip] = fields as [MappableField, MappableField];
    expect(suggestColumn(host, ['Host Name', 'cve'])).toBe('Host Name');
    expect(suggestColumn(ip, ['ip_address'])).toBe('ip_address');
    expect(suggestColumn(ip, ['cve'])).toBeNull();
  });

  it('예시 파일의 컬럼으로 제안하고, 바꾼 것만 매핑 레코드로 저장한다', async () => {
    let entries = [{ sys_id: 'e1', target_field: 'note', value_from: 'column', source_column: 'memo', match_key: false, order: 10 }];
    const created: unknown[] = [];
    const patched: unknown[] = [];
    let sampleType: string | null = null;
    server.use(
      http.get('/api/v1/table/sys_transform_map', () =>
        HttpResponse.json({ result: [{ sys_id: MAP, name: 'Assets', target_table: 'c_asset', order: 100 }] }, { headers: { 'X-Total-Count': '1' } }),
      ),
      http.get('/api/v1/table/sys_transform_entry', () => HttpResponse.json({ result: entries }, { headers: { 'X-Total-Count': String(entries.length) } })),
      http.post('/api/v1/table/sys_transform_entry', async ({ request }) => {
        created.push(await request.json());
        return HttpResponse.json({ result: { sys_id: 'new' } }, { status: 201 });
      }),
      http.patch('/api/v1/table/sys_transform_entry/e1', async ({ request }) => {
        patched.push(await request.json());
        return HttpResponse.json({ result: { sys_id: 'e1' } });
      }),
      http.get('/api/v1/ui/form/c_asset', () =>
        HttpResponse.json({
          result: { fields: { hostname: field('Hostname'), note: field('Note'), owner: field('Owner', { type: 'reference' }), sys_id: field('Sys ID') } },
        }),
      ),
      http.post(`/api/v1/import/definitions/${SOURCE}/sample`, ({ request }) => {
        sampleType = request.headers.get('Content-Type');
        return HttpResponse.json({
          result: { columns: ['HOSTNAME', 'memo', 'Owner'], rows: [{ HOSTNAME: 'web-1', memo: 'x', Owner: 'kim' }], total_rows: 4, errors: [] },
        });
      }),
    );
    expect(formExtensions('sys_import_source')).toEqual([MappingPanel]);
    renderWithShell('/x', [{ path: '/x', element: <MappingPanel table="sys_import_source" sysId={SOURCE} record={{}} values={{}} onChanged={vi.fn()} /> }]);

    // 예시 파일 전: 저장된 매핑의 컬럼만 고를 수 있다
    expect(await screen.findByLabelText('Note의 컬럼')).toHaveValue('memo');
    fireEvent.change(screen.getByLabelText('예시 파일'), { target: { files: [new File(['HOSTNAME,memo\n'], 'ex.csv')] } });
    expect(await screen.findByText('컬럼 3개, 행 4개를 읽었습니다')).toBeInTheDocument();
    expect(sampleType).toBe('application/octet-stream');

    const hostname = screen.getByLabelText('Hostname의 컬럼');
    await waitFor(() => expect(hostname).toHaveValue('HOSTNAME'));
    expect(screen.getByText('web-1')).toBeInTheDocument();
    expect(screen.getByLabelText('Owner의 컬럼')).toHaveValue('Owner');
    expect(screen.getByLabelText('Note의 컬럼')).toHaveValue('memo');
    expect(screen.getByRole('link', { name: '상세' })).toHaveAttribute('href', '/app/sys_transform_entry/e1');

    fireEvent.change(screen.getByLabelText('Owner의 컬럼'), { target: { value: '' } });
    fireEvent.click(screen.getByLabelText('Hostname을(를) 일치 키로'));
    fireEvent.click(screen.getByLabelText('Note을(를) 일치 키로'));
    fireEvent.click(screen.getByRole('button', { name: '변경 2건 저장' }));

    expect(await screen.findByText('저장했습니다.')).toBeInTheDocument();
    expect(created).toEqual([{ map: MAP, target_field: 'hostname', value_from: 'column', source_column: 'HOSTNAME', match_key: true, order: 20 }]);
    expect(patched).toEqual([{ source_column: 'memo', match_key: true }]);
    entries = [];
  });
});

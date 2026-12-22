import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { RecordValues } from '../../api/table';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { BrandingPanel, contrastWithWhite } from './BrandingPanel';
import { formExtensions } from './formExtensions';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a90';
const pair = (value: string | boolean | null) => ({ value, display_value: value === null ? '' : String(value) });

const SAVED = {
  name: 'acorp',
  active: true,
  title: '에이 주식회사',
  message: '사내 계정으로 로그인하세요.',
  footer: '© A Corp',
  accent_color: '#1d4ed8',
  background: 'plain',
  background_color: null,
  layout: 'center',
} as const;

const record = Object.fromEntries(Object.entries(SAVED).map(([k, v]) => [k, pair(v)]));

/** 영어 번역: 제목(원문별)과 안내 문구(레코드별) */
function useEnglishTranslations() {
  server.use(
    http.get('/api/v1/table/sys_translated', ({ request }) => {
      const query = new URL(request.url).searchParams.get('query') ?? '';
      const rows = query.includes('element=title') ? [{ sys_id: 't1', name: 'sys_branding', language: 'en', label: 'A Corp', sys_mod_count: 0 }] : [];
      return HttpResponse.json({ result: rows }, { headers: { 'X-Total-Count': String(rows.length) } });
    }),
    http.get('/api/v1/table/sys_translated_text', () =>
      HttpResponse.json({ result: [{ sys_id: 't2', language: 'en', value: 'Use your company account.', sys_mod_count: 0 }] }, { headers: { 'X-Total-Count': '1' } }),
    ),
  );
}

function renderPanel(values: RecordValues) {
  return renderWithShell('/x', [
    { path: '/x', element: <BrandingPanel table="sys_branding" sysId={ID} record={record} values={values} onChanged={vi.fn()} /> },
  ]);
}

const preview = () => screen.getByTestId('branding-preview');

describe('브랜딩 미리보기 (P-15 §A.6)', () => {
  it('브랜딩 폼에 등록된다', () => {
    expect(formExtensions('sys_branding')).toEqual([BrandingPanel]);
  });

  it('저장하지 않은 수정을 반영한다', () => {
    renderPanel({ ...SAVED, title: '고친 제목', message: '<b>새</b> 안내', layout: 'split_right', background: 'color', background_color: '#fef3c7' });
    const root = within(preview()).getByText('고친 제목 · 로그인').closest('[data-layout]') as HTMLElement;
    expect(root).toHaveAttribute('data-layout', 'split_right');
    expect(root).toHaveAttribute('data-background', 'color');
    expect(root.style.getPropertyValue('--color-accent')).toBe('#1d4ed8');
    expect(root.style.getPropertyValue('--brand-bg')).toBe('#fef3c7');
    expect(within(preview()).getByTestId('branding-message').textContent).toBe('<b>새</b> 안내');
    expect(preview().querySelector('b')).toBeNull();
    expect(preview()).toHaveAttribute('inert');
  });

  it('언어를 바꾸면 저장된 번역을 쓰고, 원문을 고친 항목은 고친 원문을 쓴다', async () => {
    useEnglishTranslations();
    renderPanel({ ...SAVED, footer: '© A Corp 2027' });
    expect(within(preview()).getByText('에이 주식회사 · 로그인')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('미리보기 언어'), { target: { value: 'en' } });
    expect(await within(preview()).findByText('A Corp · 로그인')).toBeInTheDocument();
    await waitFor(() => expect(within(preview()).getByTestId('branding-message')).toHaveTextContent('Use your company account.'));
    expect(within(preview()).getByTestId('branding-footer')).toHaveTextContent('© A Corp 2027');
  });

  it('대비가 부족한 강조색과 꺼진 브랜딩을 알려 준다', () => {
    renderPanel({ ...SAVED, active: false, accent_color: '#fbbf24' });
    expect(screen.getByRole('alert')).toHaveTextContent('1.6:1');
    expect(screen.getByText(/활성이 아닌 브랜딩입니다/)).toBeInTheDocument();
  });

  it('대비가 충분하면 경고하지 않고, 형식이 틀린 색은 넣지 않는다', () => {
    renderPanel({ ...SAVED, accent_color: 'red', background: 'gradient', background_color: 'url(x)' });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    const root = preview().querySelector('[data-layout]') as HTMLElement;
    expect(root.style.getPropertyValue('--color-accent')).toBe('');
    expect(root.style.getPropertyValue('--brand-bg')).toBe('');
  });

  it('대비 계산은 서버와 같다', () => {
    expect(contrastWithWhite('#ffffff')).toBeCloseTo(1, 5);
    expect(contrastWithWhite('#000000')).toBeCloseTo(21, 5);
    expect(contrastWithWhite('#0f766e')).toBeGreaterThan(4.5);
  });
});

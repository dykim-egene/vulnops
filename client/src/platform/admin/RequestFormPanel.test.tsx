import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import type { FormDefinition } from '../../api/portal';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { formExtensions } from './formExtensions';
import { RequestFormPanel } from './RequestFormPanel';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const ID = '0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a91';
const pair = (value: string | number | boolean | null) => ({ value, display_value: value === null ? '' : String(value) });

const def = (title: string): FormDefinition => ({
  form_id: 'equipment',
  title,
  description: null,
  category: null,
  questions: [
    // 관리 폼의 필드(title)와 같은 이름이어도 입력 요소 id가 겹치지 않아야 한다
    { name: 'title', label: '요약', help: null, type: 'string', mandatory: true, default_value: null, choices: null, reference_table: null, max_length: 80, reference_display: null, default_display: null },
  ],
});

function renderPanel(active = true) {
  const record = { form_id: pair('equipment'), active: pair(active), sys_mod_count: pair(3) };
  return renderWithShell('/app/sys_request_form/' + ID, [
    { path: '/app/sys_request_form/:id', element: <RequestFormPanel table="sys_request_form" sysId={ID} record={record} values={{}} onChanged={() => undefined} /> },
  ]);
}

describe('요청 양식 미리보기', () => {
  it('요청 양식 폼에만 붙는다', () => {
    expect(formExtensions('sys_request_form')).toContain(RequestFormPanel);
  });

  it('저장된 양식을 고른 언어로 입력 불가 상태로 그리고, 새로 고침으로 다시 받는다', async () => {
    const calls: string[] = [];
    let title = '장비 신청';
    server.use(
      http.get(`/api/v1/portal/forms/preview/${ID}`, ({ request }) => {
        const lang = new URL(request.url).searchParams.get('lang') ?? '';
        calls.push(lang);
        return HttpResponse.json({ result: def(lang === 'en' ? 'Request equipment' : title) });
      }),
    );
    renderPanel(false);
    const preview = await screen.findByTestId('request-form-preview');
    expect(within(preview).getByRole('heading', { name: '장비 신청' })).toBeInTheDocument();
    expect(preview).toHaveAttribute('inert');
    expect(within(preview).getByRole('textbox', { name: /요약/ })).toHaveAttribute('id', 'field-preview__title');
    expect(screen.getByText('비활성 양식이라 포털에 나오지 않습니다.')).toBeInTheDocument();
    expect(calls).toEqual(['ko']);

    fireEvent.change(screen.getByLabelText('미리보기 언어'), { target: { value: 'en' } });
    expect(await within(screen.getByTestId('request-form-preview')).findByRole('heading', { name: 'Request equipment' })).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('미리보기 언어'), { target: { value: 'ko' } });
    title = '장비 요청';
    fireEvent.click(screen.getByRole('button', { name: '새로 고침' }));
    await waitFor(() => expect(within(screen.getByTestId('request-form-preview')).getByRole('heading', { name: '장비 요청' })).toBeInTheDocument());
  });

  it('불러오지 못하면 알린다', async () => {
    server.use(http.get(`/api/v1/portal/forms/preview/${ID}`, () => HttpResponse.json({ status: 404 }, { status: 404 })));
    renderPanel();
    expect(await screen.findByRole('alert')).toHaveTextContent('미리보기를 불러오지 못했습니다.');
  });
});

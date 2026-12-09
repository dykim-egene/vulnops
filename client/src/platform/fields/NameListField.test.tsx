import { fireEvent, screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { FieldInfo } from '../../api/ui';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { server } from '../../test/msw';
import { renderWithShell } from '../../test/renderWithShell';
import { NameListField, splitNames } from './MetaFields';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const info: FieldInfo = {
  label: 'Users',
  type: 'string',
  mandatory: false,
  read_only: false,
  max_length: 4000,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: { widget: 'name_list', list_table: 'sys_user', list_field: 'user_name' },
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

describe('이름 목록 위젯', () => {
  it('쉼표 목록을 나눈다', () => {
    expect(splitNames(' a, ,b ,c')).toEqual(['a', 'b', 'c']);
  });

  it('이름을 더하고 뺀다', () => {
    server.use(http.get('/api/v1/table/sys_user', () => HttpResponse.json({ result: [] })));
    const onChange = vi.fn();
    renderWithShell('/x', [
      {
        path: '/x',
        element: (
          <NameListField
            id="f"
            name="recipient_users"
            info={info}
            value="kim, lee"
            display=""
            readOnly={false}
            mandatory={false}
            invalid={false}
            values={{}}
            dates={DEFAULT_DATE_SETTINGS}
            onChange={onChange}
          />
        ),
      },
    ]);
    const input = screen.getByRole('combobox');
    fireEvent.change(input, { target: { value: 'park' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).toHaveBeenLastCalledWith('kim, lee, park');
    fireEvent.click(screen.getByRole('button', { name: 'kim 빼기' }));
    expect(onChange).toHaveBeenLastCalledWith('lee');
  });
});

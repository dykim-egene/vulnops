import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { FieldInfo } from '../../api/ui';
import { ChoiceField } from './widgets';

const info: FieldInfo = {
  label: '우선순위',
  type: 'integer',
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: [
    { value: '2', label: '높음', inactive: false },
    { value: '3', label: '보통', inactive: false },
  ],
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

describe('ChoiceField', () => {
  it('숫자 필드의 선택 값은 숫자로 돌려준다 (같은 값으로 되돌리면 바뀌지 않은 것으로)', () => {
    const onChange = vi.fn();
    render(
      <ChoiceField
        id="p"
        name="priority"
        info={info}
        value={3}
        display="보통"
        readOnly={false}
        mandatory={false}
        invalid={false}
        values={{}}
        timeZone="UTC"
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByRole('combobox'), { target: { value: '2' } });
    expect(onChange).toHaveBeenCalledWith(2);
  });
});

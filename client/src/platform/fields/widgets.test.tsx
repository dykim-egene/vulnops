import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { FieldInfo } from '../../api/ui';
import type { FieldWidgetProps } from './types';
import { ChoiceField, HtmlField, TextField } from './widgets';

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
        dates={DEFAULT_DATE_SETTINGS}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByRole('combobox'), { target: { value: '2' } });
    expect(onChange).toHaveBeenCalledWith(2);
  });
});

describe('번역 필드 (P-19)', () => {
  const props = (type: string, readOnly: boolean, over: Partial<FieldWidgetProps> = {}): FieldWidgetProps => ({
    id: 'f',
    name: 'note',
    info: { ...info, type, choices: null },
    value: 'Hello',
    display: '안녕하세요',
    readOnly,
    mandatory: false,
    invalid: false,
    values: {},
    dates: DEFAULT_DATE_SETTINGS,
    onChange: vi.fn(),
    ...over,
  });

  it('읽기전용이면 번역을, 편집할 때는 원문을 보여 준다', () => {
    const { rerender } = render(<TextField {...props('translated_text', true)} />);
    expect(screen.getByRole('textbox')).toHaveValue('안녕하세요');
    rerender(<TextField {...props('translated_text', false)} />);
    expect(screen.getByRole('textbox')).toHaveValue('Hello');
    // 번역이 없으면 원문
    rerender(<TextField {...props('translated_field', true, { display: '' })} />);
    expect(screen.getByRole('textbox')).toHaveValue('Hello');
  });

  it('읽기전용 HTML 번역도 정제해서 표시한다', () => {
    const { container } = render(
      <HtmlField {...props('translated_html', true, { display: '<p>번역<img src=x onerror=alert(1)></p>' })} />,
    );
    expect(container).toHaveTextContent('번역');
    expect(container.querySelector('[onerror]')).toBeNull();
  });
});

import { fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { beforeEach, describe, expect, it } from 'vitest';
import { DEFAULT_DATE_SETTINGS, type DateKind, type DateSettings } from '../../shared/format/datetime';
import { applyBuiltinLanguage } from '../../shared/i18n';
import { DateInput } from './DateInput';

const settings: DateSettings = { timeZone: 'Asia/Seoul', dateFormat: 'dd/MM/yyyy', timeFormat: 'HH:mm', firstDayOfWeek: 'sunday' };
let last: string;

function Harness({ kind, initial, s = settings }: { kind: DateKind; initial: string; s?: DateSettings }) {
  const [value, setValue] = useState(initial);
  return (
    <DateInput
      kind={kind}
      value={value}
      settings={s}
      input={{ 'aria-label': 'due' }}
      onChange={(v) => {
        last = v;
        setValue(v);
      }}
    />
  );
}

const input = () => screen.getByRole('textbox', { name: 'due' });
const openCalendar = () => fireEvent.click(screen.getByRole('button', { name: 'Open calendar' }));
const focused = () => document.activeElement?.getAttribute('aria-label');

beforeEach(() => {
  last = '';
  applyBuiltinLanguage('en');
});

describe('DateInput', () => {
  it('테넌트 형식으로 표시하고, 입력은 해석되는 즉시 API 값으로 넘긴다', () => {
    render(<Harness kind="datetime" initial="2026-12-01T15:30:45Z" />);
    expect(input()).toHaveValue('02/12/2026 00:30');
    fireEvent.change(input(), { target: { value: '03/12/2026 09' } });
    expect(last).toBe('03/12/2026 09');
    fireEvent.change(input(), { target: { value: '2026-12-03 09:00' } });
    expect(last).toBe('2026-12-03T00:00:00Z');
    // 입력하는 동안에는 글자를 바꾸지 않고, 벗어나면 테넌트 형식으로 정리한다
    expect(input()).toHaveValue('2026-12-03 09:00');
    fireEvent.blur(input());
    expect(input()).toHaveValue('03/12/2026 09:00');
  });

  it('달력은 시작 요일을 따르고 고른 날짜에 원래 시각을 유지한다', () => {
    render(<Harness kind="datetime" initial="2026-12-01T15:30:45Z" />);
    openCalendar();
    expect(screen.getAllByRole('columnheader')[0]).toHaveTextContent('Sun');
    expect(screen.getByRole('gridcell', { selected: true })).toHaveTextContent('2');
    fireEvent.click(screen.getByRole('button', { name: '10/12/2026' }));
    expect(last).toBe('2026-12-09T15:30:45Z');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(focused()).toBe('Open calendar');
  });

  it('키보드로 일·주·월을 옮긴다', () => {
    render(<Harness kind="date" initial="2026-01-31" />);
    openCalendar();
    const grid = screen.getByRole('grid');
    const press = (key: string) => fireEvent.keyDown(grid, { key });
    expect(focused()).toBe('31/01/2026');
    press('PageDown');
    expect(focused()).toBe('28/02/2026');
    press('ArrowRight');
    expect(focused()).toBe('01/03/2026');
    press('ArrowUp');
    expect(focused()).toBe('22/02/2026');
    press('End');
    expect(focused()).toBe('28/02/2026');
    press('Home');
    expect(focused()).toBe('22/02/2026');
    // 기본 동작을 막아야 바깥 대화상자가 함께 닫히지 않는다 (막으면 false)
    expect(fireEvent.keyDown(grid, { key: 'Escape' })).toBe(false);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(last).toBe('');
  });

  it('읽기전용이면 달력 버튼과 형식 안내가 없다', () => {
    render(<DateInput kind="date" value="2026-12-02" settings={DEFAULT_DATE_SETTINGS} readOnly onChange={() => {}} />);
    expect(screen.getByRole('textbox')).toHaveValue('2026-12-02');
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    expect(screen.getByRole('textbox')).not.toHaveAttribute('placeholder');
  });
});

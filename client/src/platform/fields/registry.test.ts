import { describe, expect, it, vi } from 'vitest';
import type { FieldInfo } from '../../api/ui';
import { ConditionsField, TableNameField } from './MetaFields';
import { ReferenceField } from './ReferenceField';
import { widgetFor } from './registry';
import { dependentTable } from './types';
import { ChoiceField, ReadOnlyText, TextField } from './widgets';

const info = (type: string, extra: Partial<FieldInfo> = {}): FieldInfo => ({
  label: 'x',
  type,
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
  ...extra,
});

describe('필드 위젯 레지스트리', () => {
  it('딕셔너리 type과 attributes.widget으로만 고른다', () => {
    expect(widgetFor(info('string'))).toBe(TextField);
    expect(widgetFor(info('translated_field'))).toBe(TextField);
    expect(widgetFor(info('translated_text'))).toBe(TextField);
    expect(widgetFor(info('reference'))).toBe(ReferenceField);
    expect(widgetFor(info('conditions'))).toBe(ConditionsField);
    expect(widgetFor(info('string', { attributes: { widget: 'table_name' } }))).toBe(TableNameField);
    // choice 목록이 있는 integer는 선택 상자
    expect(widgetFor(info('integer', { choices: [{ value: '1', label: '1', inactive: false }] }))).toBe(ChoiceField);
  });

  it('모르는 타입은 읽기전용 텍스트 + 경고 1회', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    expect(widgetFor(info('hologram'))).toBe(ReadOnlyText);
    expect(widgetFor(info('hologram'))).toBe(ReadOnlyText);
    expect(warn).toHaveBeenCalledTimes(1);
  });

  it('dependent 필드 값에서 대상 테이블 (table.field면 앞부분)', () => {
    const cond = info('conditions', { attributes: { dependent: 'name' } });
    expect(dependentTable({ info: cond, values: { name: 'sys_user.email' } })).toBe('sys_user');
    expect(dependentTable({ info: cond, values: { name: 'Bad Name' } })).toBeNull();
    expect(dependentTable({ info: info('conditions'), values: { name: 'sys_user' } })).toBeNull();
  });
});

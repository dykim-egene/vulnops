import type { ComponentType } from 'react';
import type { FieldInfo } from '../../api/ui';
import { CodeEditorField } from './CodeEditorField';
import { ConditionsField, FieldNameField, NameListField, TableNameField } from './MetaFields';
import { ReferenceField } from './ReferenceField';
import { WorkHoursField } from '../sla/WorkHoursField';
import type { FieldWidgetProps } from './types';
import {
  BooleanField,
  ChoiceField,
  DateField,
  HtmlField,
  JournalPlaceholder,
  LinkTextField,
  NumberField,
  PasswordField,
  ReadOnlyText,
  TextField,
} from './widgets';

type Widget = ComponentType<FieldWidgetProps>;

/** 딕셔너리 type → 위젯 (P-08 §6.3). 테이블 이름으로 분기하지 않는다 — `attributes.widget`만 본다. */
const BY_TYPE: Record<string, Widget> = {
  string: TextField,
  integer: NumberField,
  long: NumberField,
  decimal: NumberField,
  boolean: BooleanField,
  choice: ChoiceField,
  reference: ReferenceField,
  glide_date_time: DateField,
  glide_date: DateField,
  conditions: ConditionsField,
  script: CodeEditorField,
  json: CodeEditorField,
  html: HtmlField,
  // 번역 필드(P-19): 폼은 원문을 편집한다. 번역은 sys_translated·sys_translated_text 레코드
  translated_field: TextField,
  translated_text: TextField,
  translated_html: HtmlField,
  url: LinkTextField,
  email: LinkTextField,
  password: PasswordField,
  // password2: 서버가 AES-GCM으로 저장하고 조회에서 뺀다 (P-10 §6.1) — 화면은 password와 같은 쓰기 전용 입력
  password2: PasswordField,
  GUID: ReadOnlyText,
  sys_class_name: ReadOnlyText,
  journal: JournalPlaceholder,
};

const BY_WIDGET: Record<string, Widget> = {
  table_name: TableNameField,
  field_name: FieldNameField,
  name_list: NameListField,
};

/** 렌더링하지 않는 타입 */
export const HIDDEN_TYPES: ReadonlySet<string> = new Set(['collection']);

const warned = new Set<string>();

export function widgetFor(info: FieldInfo): Widget {
  const custom = info.attributes.widget ? BY_WIDGET[info.attributes.widget] : undefined;
  if (custom && info.type === 'string') return custom;
  if (info.type === 'json' && info.attributes.widget === 'work_hours') return WorkHoursField;
  // choice 목록이 있는 string·integer는 선택 상자
  if (info.choices && info.choices.length > 0 && info.type !== 'boolean') return ChoiceField;
  const widget = BY_TYPE[info.type];
  if (widget) return widget;
  if (!warned.has(info.type)) {
    warned.add(info.type);
    console.warn(`Unknown field type '${info.type}' — shown as read-only`);
  }
  return ReadOnlyText;
}

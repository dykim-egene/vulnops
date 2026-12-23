import type { FieldInfo, FormBundle, LayoutElement } from '../../api/ui';
import type { FormDefinition, Question } from '../../api/portal';
import type { FieldMessage } from '../form/useDynamicForm';

/**
 * 요청 양식 질문 → 범용 폼 번들 (P-15 §C.3). 질문 입력은 같은 타입의 필드 컴포넌트를 그대로 쓰고, 화면 검사도 폼과 같은 `validate`를 쓴다.
 * 이 번들은 화면에서만 쓰는 가짜 번들이다: 스크립트·정책이 없고 `table`은 비어 있다.
 */

/** 질문 타입 → 딕셔너리 type (`platform/fields/registry`의 위젯 선택 기준) */
const FIELD_TYPE: Record<string, string> = {
  string: 'string',
  text: 'string',
  email: 'email',
  integer: 'integer',
  boolean: 'boolean',
  choice: 'choice',
  reference: 'reference',
  date: 'glide_date',
  date_time: 'glide_date_time',
};

export const isInputQuestion = (q: Question) => q.type !== 'label';

function fieldInfo(q: Question): FieldInfo {
  return {
    label: q.label,
    type: FIELD_TYPE[q.type] ?? 'string',
    mandatory: q.mandatory,
    read_only: false,
    max_length: q.max_length,
    choices: q.type === 'choice' ? (q.choices ?? []).map((c) => ({ ...c, inactive: false })) : null,
    reference: q.type === 'reference' ? q.reference_table : null,
    reference_display: q.type === 'reference' ? q.reference_display : null,
    attributes: {},
    default_value: q.default_value,
    auto_number: false,
    can_read: true,
    can_write: true,
  };
}

/**
 * 정의 → 번들. 표시 문구(label)만 있는 질문은 일반 텍스트 요소.
 * @param prefix 필드 이름 앞에 붙인다. 관리 화면 폼 안의 미리보기에서 입력 요소 id(`field-{이름}`)가 폼 필드와 겹치지 않게 한다
 */
export function questionBundle(def: FormDefinition, prefix = ''): FormBundle {
  const fields: Record<string, FieldInfo> = {};
  const elements: LayoutElement[] = [];
  for (const q of def.questions) {
    if (isInputQuestion(q)) {
      fields[prefix + q.name] = fieldInfo(q);
      elements.push({ field: prefix + q.name, span: 'full' });
    } else {
      elements.push({ type: 'annotation', text: q.help ? `${q.label}\n${q.help}` : q.label, span: 'full' });
    }
  }
  return {
    table: '',
    label: def.title,
    view: 'portal',
    resolved_from: 'portal',
    display_field: null,
    layout: { version: 1, sections: [{ id: 'questions', title: null, columns: 1, elements }] },
    fields,
    permissions: { create: true, write: true, delete: false },
    related_lists: [],
    tabs: { history: false, versions: false },
    ui_policies: [],
    client_scripts: [],
    ui_scripts: [],
  };
}

/** 질문 도움말은 필드 아래 안내 문구로 (오류가 있으면 오류가 대신 보인다) */
export function helpMessages(def: FormDefinition, prefix = ''): Record<string, FieldMessage> {
  return Object.fromEntries(def.questions.filter((q) => isInputQuestion(q) && q.help).map((q) => [prefix + q.name, { type: 'info', text: q.help ?? '' }]));
}

/** 참조 기본값의 표시 값 (서버가 제출자 권한으로 읽은 값) */
export function defaultDisplays(def: FormDefinition, prefix = ''): Record<string, string> {
  return Object.fromEntries(def.questions.filter((q) => q.type === 'reference' && q.default_value && q.default_display).map((q) => [prefix + q.name, q.default_display ?? '']));
}

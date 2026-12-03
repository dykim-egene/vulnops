import type { FormLayout, LayoutElement, LayoutSection, RelatedListRef } from '../../api/ui';

/**
 * 폼 디자이너 상태와 조작 (P-08 §10). 모두 순수 함수 — 드래그·키보드 버튼이 같은 함수를 쓴다.
 * 요소마다 드래그용 안정 키(`key`)를 붙이고 저장할 때 뗀다. 규칙: `docs/platform/form-schema.md`.
 */
export type DesignerElement = LayoutElement & { key: string };

export interface DesignerSection extends Omit<LayoutSection, 'elements'> {
  elements: DesignerElement[];
}

export interface DesignerState {
  sections: DesignerSection[];
  related_lists: RelatedListRef[];
  /** spacer·annotation 키 발급용 */
  seq: number;
}

export const MAX_SECTIONS = 20;
export const MAX_SECTION_ELEMENTS = 100;
export const MAX_ELEMENTS = 200;
export const MAX_RELATED = 10;
const SECTION_ID = /^[a-z][a-z0-9_]{0,39}$/;

export const fieldKey = (field: string) => `f:${field}`;
const isField = (el: LayoutElement): el is { field: string; span?: 'full' } => 'field' in el;

export function fromLayout(layout: FormLayout): DesignerState {
  let seq = 0;
  const keys = new Set<string>();
  // 중복 필드(잘못 저장된 레이아웃)도 키는 겹치지 않게 — 검사에서 중복으로 보고한다
  const keyOf = (el: LayoutElement): string => {
    const key = isField(el) && !keys.has(fieldKey(el.field)) ? fieldKey(el.field) : `x:${++seq}`;
    keys.add(key);
    return key;
  };
  const sections = layout.sections.map((s) => ({
    ...s,
    elements: s.elements.map((el): DesignerElement => ({ ...el, key: keyOf(el) })),
  }));
  return { sections, related_lists: [...(layout.related_lists ?? [])], seq };
}

function stripKey(el: DesignerElement): LayoutElement {
  const copy: Partial<DesignerElement> = { ...el };
  delete copy.key;
  return copy as LayoutElement;
}

export function toLayout(state: DesignerState): FormLayout {
  return {
    version: 1,
    sections: state.sections.map((s) => ({
      id: s.id,
      title: s.title && s.title.trim() !== '' ? s.title : null,
      columns: s.columns,
      elements: s.elements.map(stripKey),
    })),
    related_lists: state.related_lists,
  };
}

export function usedFields(state: DesignerState): Set<string> {
  const used = new Set<string>();
  for (const s of state.sections) for (const el of s.elements) if (isField(el)) used.add(el.field);
  return used;
}

/** 팔레트: 아직 배치하지 않은 필드 (이름순) */
export function paletteFields(state: DesignerState, all: string[]): string[] {
  const used = usedFields(state);
  return all.filter((f) => !used.has(f)).sort();
}

/** 요소 위치 */
export function locate(state: DesignerState, key: string): { section: number; index: number } | null {
  for (let s = 0; s < state.sections.length; s++) {
    const index = state.sections[s]?.elements.findIndex((el) => el.key === key) ?? -1;
    if (index >= 0) return { section: s, index };
  }
  return null;
}

function withSections(state: DesignerState, sections: DesignerSection[]): DesignerState {
  return { ...state, sections };
}

function insertAt<T>(list: T[], index: number, item: T): T[] {
  const i = Math.max(0, Math.min(index, list.length));
  return [...list.slice(0, i), item, ...list.slice(i)];
}

/** 팔레트 필드를 섹션에 넣는다. 이미 배치된 필드면 그대로 (폼 전체에서 1번만) */
export function addField(state: DesignerState, sectionId: string, field: string, index = Number.MAX_SAFE_INTEGER): DesignerState {
  if (usedFields(state).has(field)) return state;
  return insertElement(state, sectionId, { field, key: fieldKey(field) }, index);
}

export function addSpacer(state: DesignerState, sectionId: string): DesignerState {
  const seq = state.seq + 1;
  return insertElement({ ...state, seq }, sectionId, { type: 'spacer', key: `x:${seq}` }, Number.MAX_SAFE_INTEGER);
}

export function addAnnotation(state: DesignerState, sectionId: string, text: string): DesignerState {
  const seq = state.seq + 1;
  return insertElement({ ...state, seq }, sectionId, { type: 'annotation', text: text.slice(0, 500), key: `x:${seq}` }, Number.MAX_SAFE_INTEGER);
}

function insertElement(state: DesignerState, sectionId: string, el: DesignerElement, index: number): DesignerState {
  return withSections(
    state,
    state.sections.map((s) => (s.id === sectionId ? { ...s, elements: insertAt(s.elements, index, el) } : s)),
  );
}

/** 요소를 다른 위치(같은·다른 섹션)로 옮긴다. `index`는 옮긴 뒤 대상 섹션에서의 위치 */
export function moveElement(state: DesignerState, key: string, toSectionId: string, index: number): DesignerState {
  const from = locate(state, key);
  const target = state.sections.findIndex((s) => s.id === toSectionId);
  if (!from || target < 0) return state;
  const el = state.sections[from.section]?.elements[from.index];
  if (!el) return state;
  const removed = state.sections.map((s, i) => (i === from.section ? { ...s, elements: s.elements.filter((e) => e.key !== key) } : s));
  return withSections(
    state,
    removed.map((s, i) => (i === target ? { ...s, elements: insertAt(s.elements, index, el) } : s)),
  );
}

/** 키보드 대안: 같은 섹션 안 위·아래 (끝에서는 이웃 섹션으로 넘어가지 않는다) */
export function moveWithin(state: DesignerState, key: string, delta: -1 | 1): DesignerState {
  const at = locate(state, key);
  const section = at ? state.sections[at.section] : undefined;
  if (!at || !section) return state;
  const next = at.index + delta;
  if (next < 0 || next >= section.elements.length) return state;
  return moveElement(state, key, section.id, next);
}

/** 키보드 대안: 이전·다음 섹션의 끝으로 */
export function moveToSection(state: DesignerState, key: string, delta: -1 | 1): DesignerState {
  const at = locate(state, key);
  const target = at ? state.sections[at.section + delta] : undefined;
  if (!at || !target) return state;
  return moveElement(state, key, target.id, target.elements.length);
}

export function removeElement(state: DesignerState, key: string): DesignerState {
  return withSections(
    state,
    state.sections.map((s) => ({ ...s, elements: s.elements.filter((el) => el.key !== key) })),
  );
}

export function toggleSpan(state: DesignerState, key: string): DesignerState {
  return withSections(
    state,
    state.sections.map((s) => ({
      ...s,
      elements: s.elements.map((el) => {
        if (el.key !== key) return el;
        if (el.span === 'full') {
          const rest = { ...el };
          delete rest.span;
          return rest;
        }
        return { ...el, span: 'full' as const };
      }),
    })),
  );
}

/** 새 섹션 id: `section_N` 중 비어 있는 것 */
export function addSection(state: DesignerState, title: string | null = null): DesignerState {
  if (state.sections.length >= MAX_SECTIONS) return state;
  const ids = new Set(state.sections.map((s) => s.id));
  let n = state.sections.length + 1;
  while (ids.has(`section_${n}`)) n++;
  return withSections(state, [...state.sections, { id: `section_${n}`, title, columns: 2, elements: [] }]);
}

/** 섹션 삭제: 요소는 팔레트로 돌아간다. 마지막 섹션은 지울 수 없다 */
export function removeSection(state: DesignerState, id: string): DesignerState {
  if (state.sections.length <= 1) return state;
  return withSections(
    state,
    state.sections.filter((s) => s.id !== id),
  );
}

export function moveSection(state: DesignerState, id: string, toIndex: number): DesignerState {
  const from = state.sections.findIndex((s) => s.id === id);
  const section = state.sections[from];
  if (!section || toIndex < 0 || toIndex >= state.sections.length || toIndex === from) return state;
  const rest = state.sections.filter((s) => s.id !== id);
  return withSections(state, insertAt(rest, toIndex, section));
}

export function updateSection(state: DesignerState, id: string, patch: Partial<Pick<DesignerSection, 'title' | 'columns'>>): DesignerState {
  return withSections(
    state,
    state.sections.map((s) => (s.id === id ? { ...s, ...patch } : s)),
  );
}

export function addRelatedList(state: DesignerState, rl: RelatedListRef): DesignerState {
  if (state.related_lists.length >= MAX_RELATED) return state;
  if (state.related_lists.some((x) => x.table === rl.table && x.field === rl.field)) return state;
  return { ...state, related_lists: [...state.related_lists, rl] };
}

export function removeRelatedList(state: DesignerState, index: number): DesignerState {
  return { ...state, related_lists: state.related_lists.filter((_, i) => i !== index) };
}

/**
 * 저장 전 클라이언트 검사 (UX. 최종 검사는 서버 `FormLayoutValidator`). 메시지 키와 JSON 경로를 돌려준다.
 * 레이아웃에 남은 삭제·비활성 필드(`known`에 없음)는 오류로 표시하고 제거를 제안한다 (form-schema.md).
 */
export type LayoutProblem =
  | { code: 'unknownField'; path: string; field: string }
  | { code: 'duplicateField'; path: string; field: string }
  | { code: 'sectionId'; path: string }
  | { code: 'tooMany'; path: string };

export function validateLayout(state: DesignerState, known: Set<string>): LayoutProblem[] {
  const problems: LayoutProblem[] = [];
  const seen = new Set<string>();
  const ids = new Set<string>();
  let total = 0;
  if (state.sections.length === 0 || state.sections.length > MAX_SECTIONS) problems.push({ code: 'tooMany', path: 'sections' });
  state.sections.forEach((s, si) => {
    if (!SECTION_ID.test(s.id) || ids.has(s.id)) problems.push({ code: 'sectionId', path: `sections[${si}].id` });
    ids.add(s.id);
    if (s.elements.length > MAX_SECTION_ELEMENTS) problems.push({ code: 'tooMany', path: `sections[${si}].elements` });
    total += s.elements.length;
    s.elements.forEach((el, ei) => {
      if (!isField(el)) return;
      const path = `sections[${si}].elements[${ei}]`;
      if (!known.has(el.field)) problems.push({ code: 'unknownField', path, field: el.field });
      else if (seen.has(el.field)) problems.push({ code: 'duplicateField', path, field: el.field });
      seen.add(el.field);
    });
  });
  if (total > MAX_ELEMENTS) problems.push({ code: 'tooMany', path: 'sections' });
  if (state.related_lists.length > MAX_RELATED) problems.push({ code: 'tooMany', path: 'related_lists' });
  return problems;
}

/** 레이아웃에 남은 알 수 없는 필드 요소를 모두 뺀다 (경고 → 제거 제안) */
export function removeUnknownFields(state: DesignerState, known: Set<string>): DesignerState {
  return withSections(
    state,
    state.sections.map((s) => ({ ...s, elements: s.elements.filter((el) => !isField(el) || known.has(el.field)) })),
  );
}

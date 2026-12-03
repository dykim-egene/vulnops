import { describe, expect, it } from 'vitest';
import type { FormLayout } from '../../api/ui';
import {
  addAnnotation,
  addField,
  addRelatedList,
  addSection,
  addSpacer,
  fromLayout,
  moveElement,
  moveSection,
  moveToSection,
  moveWithin,
  paletteFields,
  removeElement,
  removeSection,
  removeUnknownFields,
  toggleSpan,
  toLayout,
  updateSection,
  validateLayout,
} from './designerModel';

const layout: FormLayout = {
  version: 1,
  sections: [
    { id: 'main', title: null, columns: 2, elements: [{ field: 'a' }, { field: 'b', span: 'full' }, { type: 'spacer' }] },
    { id: 'more', title: '추가', columns: 1, elements: [{ field: 'c' }, { type: 'annotation', text: '설명' }] },
  ],
  related_lists: [{ table: 'c_child', field: 'parent', label: '자식', view: '' }],
};
const known = new Set(['a', 'b', 'c', 'd', 'e']);
const fieldsOf = (l: FormLayout, i: number) => l.sections[i]?.elements.map((el) => ('field' in el ? el.field : el.type));

describe('designerModel', () => {
  it('레이아웃 → 상태 → 레이아웃이 그대로 돌아온다 (키는 저장하지 않는다)', () => {
    const back = toLayout(fromLayout(layout));
    expect(back).toEqual(layout);
    expect(JSON.stringify(back)).not.toContain('"key"');
  });

  it('팔레트는 배치하지 않은 필드만, 같은 필드는 두 번 넣을 수 없다', () => {
    const s = fromLayout(layout);
    expect(paletteFields(s, ['e', 'a', 'd'])).toEqual(['d', 'e']);
    const added = addField(s, 'more', 'd', 0);
    expect(fieldsOf(toLayout(added), 1)).toEqual(['d', 'c', 'annotation']);
    expect(addField(added, 'main', 'd')).toBe(added);
  });

  it('섹션 안·섹션 간 이동 (드래그와 같은 결과)', () => {
    const s = fromLayout(layout);
    expect(fieldsOf(toLayout(moveElement(s, 'f:a', 'main', 2)), 0)).toEqual(['b', 'spacer', 'a']);
    const moved = moveElement(s, 'f:a', 'more', 1);
    expect(fieldsOf(toLayout(moved), 0)).toEqual(['b', 'spacer']);
    expect(fieldsOf(toLayout(moved), 1)).toEqual(['c', 'a', 'annotation']);
  });

  it('키보드 대안: 위·아래는 섹션 안에서만, 이전·다음 섹션은 끝으로', () => {
    const s = fromLayout(layout);
    expect(moveWithin(s, 'f:a', -1)).toBe(s);
    expect(fieldsOf(toLayout(moveWithin(s, 'f:a', 1)), 0)).toEqual(['b', 'a', 'spacer']);
    expect(moveToSection(s, 'f:a', -1)).toBe(s);
    expect(fieldsOf(toLayout(moveToSection(s, 'f:a', 1)), 1)).toEqual(['c', 'annotation', 'a']);
    expect(fieldsOf(toLayout(moveToSection(s, 'f:c', -1)), 0)).toEqual(['a', 'b', 'spacer', 'c']);
  });

  it('섹션 추가·이동·수정·삭제 (마지막 섹션은 남긴다)', () => {
    let s = addSection(fromLayout(layout));
    expect(s.sections.map((x) => x.id)).toEqual(['main', 'more', 'section_3']);
    s = moveSection(s, 'section_3', 0);
    expect(s.sections.map((x) => x.id)).toEqual(['section_3', 'main', 'more']);
    s = updateSection(s, 'section_3', { title: '처음', columns: 1 });
    expect(toLayout(s).sections[0]).toMatchObject({ title: '처음', columns: 1 });
    s = removeSection(removeSection(s, 'main'), 'more');
    expect(s.sections.map((x) => x.id)).toEqual(['section_3']);
    expect(removeSection(s, 'section_3')).toBe(s);
    // 섹션을 지우면 필드는 팔레트로
    expect(paletteFields(s, ['a', 'b', 'c'])).toEqual(['a', 'b', 'c']);
  });

  it('빈 칸·설명·한 행 전체·제거', () => {
    let s = addSpacer(fromLayout(layout), 'more');
    s = addAnnotation(s, 'more', 'x'.repeat(600));
    const more = toLayout(s).sections[1]?.elements ?? [];
    expect(more.map((el) => ('field' in el ? el.field : el.type))).toEqual(['c', 'annotation', 'spacer', 'annotation']);
    expect(more[3]).toEqual({ type: 'annotation', text: 'x'.repeat(500) });
    s = toggleSpan(toggleSpan(s, 'f:a'), 'f:b');
    expect(toLayout(s).sections[0]?.elements.slice(0, 2)).toEqual([{ field: 'a', span: 'full' }, { field: 'b' }]);
    expect(fieldsOf(toLayout(removeElement(s, 'f:a')), 0)).toEqual(['b', 'spacer']);
  });

  it('관련 목록은 같은 (table, field)를 두 번 넣지 않는다', () => {
    const s = fromLayout(layout);
    expect(addRelatedList(s, { table: 'c_child', field: 'parent', label: 'x', view: '' })).toBe(s);
    expect(addRelatedList(s, { table: 'c_other', field: 'task', label: '', view: '' }).related_lists).toHaveLength(2);
  });

  it('없는 필드·중복 필드·잘못된 섹션 id를 보고하고, 없는 필드는 한 번에 뺄 수 있다', () => {
    const bad: FormLayout = {
      version: 1,
      sections: [
        { id: 'main', title: null, columns: 2, elements: [{ field: 'a' }, { field: 'gone' }, { field: 'a' }] },
        { id: 'Main-2', title: null, columns: 1, elements: [] },
      ],
    };
    const s = fromLayout(bad);
    // 중복 필드도 드래그 키는 겹치지 않는다
    expect(new Set(s.sections[0]?.elements.map((el) => el.key)).size).toBe(3);
    expect(validateLayout(s, known)).toEqual([
      { code: 'unknownField', path: 'sections[0].elements[1]', field: 'gone' },
      { code: 'duplicateField', path: 'sections[0].elements[2]', field: 'a' },
      { code: 'sectionId', path: 'sections[1].id' },
    ]);
    expect(validateLayout(removeUnknownFields(s, known), known).map((p) => p.code)).toEqual(['duplicateField', 'sectionId']);
    expect(validateLayout(fromLayout(layout), known)).toEqual([]);
  });
});

import { describe, expect, it } from 'vitest';
import { asObject, diffJson } from './jsonDiff';

describe('diffJson', () => {
  it('최상위 키별 추가·삭제·변경만 돌려준다', () => {
    expect(diffJson({ a: 1, b: { x: 1 }, c: 'same' }, { b: { x: 2 }, c: 'same', d: true })).toEqual([
      { key: 'a', kind: 'removed', before: '1', after: null },
      { key: 'b', kind: 'changed', before: '{\n  "x": 1\n}', after: '{\n  "x": 2\n}' },
      { key: 'd', kind: 'added', before: null, after: 'true' },
    ]);
    expect(diffJson(null, null)).toEqual([]);
  });

  it('json 필드 값은 객체 또는 JSON 문자열', () => {
    expect(asObject('{"a":1}')).toEqual({ a: 1 });
    expect(asObject({ a: 1 })).toEqual({ a: 1 });
    expect(asObject('[1]')).toBeNull();
    expect(asObject('{bad')).toBeNull();
    expect(asObject(null)).toBeNull();
  });
});

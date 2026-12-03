import { describe, expect, it } from 'vitest';
import {
  completeConditions,
  conditionsOf,
  equalsValues,
  parseQuery,
  QuerySyntaxError,
  serializeQuery,
  truncateConditions,
  withOrder,
} from './encodedQuery';

describe('encodedQuery', () => {
  it('AND·OR·NQ·정렬을 파싱하고 같은 문자열로 직렬화한다', () => {
    const q = 'state=open^priority<=2^ORassigned_to.name=x^NQactive=true^ORDERBYDESCsys_updated_on';
    const parsed = parseQuery(q);
    expect(parsed.groups).toHaveLength(2);
    expect(parsed.groups[0]?.map((c) => [c.field, c.operator, c.value, c.or])).toEqual([
      ['state', '=', 'open', false],
      ['priority', '<=', '2', false],
      ['assigned_to.name', '=', 'x', true],
    ]);
    expect(parsed.orderBy).toEqual([{ field: 'sys_updated_on', desc: true }]);
    expect(serializeQuery(parsed)).toBe(q);
  });

  it('긴 연산자를 먼저 매칭하고 값 안의 ^^를 보존한다', () => {
    const parsed = parseQuery('stateNOT INa,b^titleISNOTEMPTY^short_descriptionLIKEa^^b');
    expect(conditionsOf(parsed).map((c) => c.operator)).toEqual(['NOT IN', 'ISNOTEMPTY', 'LIKE']);
    expect(conditionsOf(parsed)[2]?.value).toBe('a^b');
    expect(serializeQuery(parsed)).toBe('stateNOT INa,b^titleISNOTEMPTY^short_descriptionLIKEa^^b');
  });

  it('허용되지 않는 연산자·앞 조건 없는 OR는 오류', () => {
    expect(() => parseQuery('stateCONTAINSx')).toThrow(QuerySyntaxError);
    expect(() => parseQuery('ORstate=1')).toThrow(QuerySyntaxError);
    expect(() => parseQuery('stateISEMPTYx')).toThrow(QuerySyntaxError);
  });

  it('breadcrumb은 앞의 조건만 남기고 정렬은 유지한다', () => {
    const parsed = parseQuery('a=1^b=2^NQc=3^ORDERBYa');
    expect(serializeQuery(truncateConditions(parsed, 2))).toBe('a=1^b=2^ORDERBYa');
    expect(serializeQuery(truncateConditions(parsed, 3))).toBe('a=1^b=2^NQc=3^ORDERBYa');
    expect(serializeQuery(truncateConditions(parsed, 0))).toBe('ORDERBYa');
    expect(serializeQuery(withOrder(parsed, { field: 'b', desc: true }))).toBe('a=1^b=2^NQc=3^ORDERBYDESCb');
  });

  it('필드를 고르지 않은 조건은 직렬화에서 뺀다', () => {
    const q = parseQuery('state=open^ORDERBYnumber');
    const g = q.groups[0] ?? [];
    const draft = {
      ...q,
      groups: [[...g, { field: '', operator: '=' as const, value: '', or: true }], [{ field: 'owner.', operator: '=' as const, value: '', or: false }]],
    };
    expect(serializeQuery(completeConditions(draft))).toBe('state=open^ORDERBYnumber');
  });

  it('새 레코드 초기값은 = 조건만', () => {
    expect(equalsValues('parent=abc^state=open^priority>1')).toEqual({ parent: 'abc', state: 'open' });
    expect(equalsValues('a=1^ORb=2')).toEqual({ a: '1' });
    expect(equalsValues('bad query')).toEqual({});
  });
});

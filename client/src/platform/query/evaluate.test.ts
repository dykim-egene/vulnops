import { describe, expect, it } from 'vitest';
import type { FieldValue } from '../../api/table';
import type { FieldInfo } from '../../api/ui';
import { parseQuery } from './encodedQuery';
import { evaluateQuery } from './evaluate';

const info = (type: string): FieldInfo => ({
  label: type,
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
});

const fields = {
  state: info('choice'),
  title: info('string'),
  score: info('decimal'),
  count: info('integer'),
  flag: info('boolean'),
  owner: info('reference'),
  other: info('reference'),
  due: info('glide_date_time'),
};

const matches = (query: string, values: Record<string, FieldValue>) =>
  evaluateQuery(parseQuery(query), { values, fields, userId: 'u1' });

describe('evaluateQuery (UI Policy 조건, 서버 RecordMatcher와 같은 의미)', () => {
  it('빈 조건은 참', () => {
    expect(matches('', {})).toBe(true);
  });

  it('= / != / 빈 값', () => {
    expect(matches('state=open', { state: 'open' })).toBe(true);
    expect(matches('state=open', { state: 'Open' })).toBe(false);
    expect(matches('state!=open', { state: null })).toBe(true);
    expect(matches('state=', { state: '' })).toBe(true);
    expect(matches('state!=', { state: 'x' })).toBe(true);
  });

  it('숫자·불리언·날짜 비교', () => {
    expect(matches('score>=7.0', { score: '9.8' })).toBe(true);
    expect(matches('score<7', { score: '9.8' })).toBe(false);
    expect(matches('count=3', { count: 3 })).toBe(true);
    expect(matches('flag=true', { flag: true })).toBe(true);
    expect(matches('flag=false', { flag: true })).toBe(false);
    expect(matches('due<2026-12-02 00:00:00', { due: '2026-12-01T09:00:00Z' })).toBe(true);
    expect(matches('scoreBETWEEN1@5', { score: '5' })).toBe(true);
    // 빈 값과의 크기 비교는 거짓
    expect(matches('score<7', { score: null })).toBe(false);
  });

  it('IN / 패턴 연산자(대소문자 무시) / 비어 있음', () => {
    expect(matches('stateINopen,closed', { state: 'closed' })).toBe(true);
    expect(matches('stateNOT INopen,closed', { state: 'new' })).toBe(true);
    expect(matches('titleLIKEsql', { title: 'Blind SQL injection' })).toBe(true);
    expect(matches('titleSTARTSWITHblind', { title: 'Blind SQL' })).toBe(true);
    expect(matches('titleNOT LIKEsql', { title: null })).toBe(true);
    expect(matches('titleISEMPTY', { title: '' })).toBe(true);
    expect(matches('titleISNOTEMPTY', {})).toBe(false);
    expect(matches('titleANYTHING', {})).toBe(true);
  });

  it('AND·^OR·^NQ 묶음', () => {
    expect(matches('state=open^title=a', { state: 'open', title: 'b' })).toBe(false);
    expect(matches('state=open^ORstate=new^title=a', { state: 'new', title: 'a' })).toBe(true);
    expect(matches('state=closed^NQtitle=a', { state: 'open', title: 'a' })).toBe(true);
  });

  it('SAMEAS·javascript:gs.getUserID() 치환', () => {
    expect(matches('ownerSAMEASother', { owner: 'x', other: 'x' })).toBe(true);
    expect(matches('ownerNSAMEASother', { owner: 'x', other: null })).toBe(true);
    expect(matches('owner=javascript:gs.getUserID()', { owner: 'u1' })).toBe(true);
    expect(matches('owner!=javascript:gs.getUserID()', { owner: 'u2' })).toBe(true);
  });
});

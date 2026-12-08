import { describe, expect, it } from 'vitest';
import type { FieldInfo, UiPolicy, UiPolicyAction } from '../../api/ui';
import { isMandatory } from '../fields/types';
import { applyPolicies, fieldState } from './uiPolicy';

const info = (extra: Partial<FieldInfo> = {}): FieldInfo => ({
  label: 'f',
  type: 'string',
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

const fields = { severity: info(), justification: info(), note: info() };

const action = (field: string, a: Partial<UiPolicyAction>): UiPolicyAction => ({
  field,
  visible: 'leave',
  mandatory: 'leave',
  read_only: 'leave',
  ...a,
});

const policy = (conditions: string, actions: UiPolicyAction[], extra: Partial<UiPolicy> = {}): UiPolicy => ({
  sys_id: Math.random().toString(36),
  table: 't',
  short_description: conditions,
  conditions,
  on_load: true,
  reverse_if_false: true,
  order: 100,
  actions,
  ...extra,
});

const ctx = (values: Record<string, string | null>) => ({ values, fields, userId: 'u1' });

describe('applyPolicies (P-08 §7)', () => {
  const critical = policy('severity=CRITICAL', [action('justification', { mandatory: 'true', visible: 'true' })]);

  it('조건 참이면 액션, 거짓이면 reverse_if_false로 반대 값', () => {
    expect(applyPolicies([critical], ctx({ severity: 'CRITICAL' }), false).justification).toEqual({
      mandatory: true,
      visible: true,
    });
    expect(applyPolicies([critical], ctx({ severity: 'LOW' }), false).justification).toEqual({
      mandatory: false,
      visible: false,
    });
  });

  it('reverse_if_false=false면 거짓일 때 아무것도 하지 않는다', () => {
    const p = { ...critical, reverse_if_false: false };
    expect(applyPolicies([p], ctx({ severity: 'LOW' }), false).justification).toBeUndefined();
  });

  it('leave는 반대 값도 적용하지 않는다', () => {
    const p = policy('severity=CRITICAL', [action('note', { read_only: 'true' })]);
    expect(applyPolicies([p], ctx({ severity: 'LOW' }), false).note).toEqual({ readOnly: false });
    expect(applyPolicies([p], ctx({ severity: 'LOW' }), false).note?.visible).toBeUndefined();
  });

  it('order가 큰(뒤) 정책이 이긴다', () => {
    const first = policy('', [action('note', { visible: 'false' })], { order: 10 });
    const second = policy('', [action('note', { visible: 'true' })], { order: 20 });
    expect(applyPolicies([first, second], ctx({}), false).note?.visible).toBe(true);
    expect(applyPolicies([second, first], ctx({}), false).note?.visible).toBe(false);
  });

  it('로드 직후에는 on_load 정책만', () => {
    const p = { ...critical, on_load: false };
    expect(applyPolicies([p], ctx({ severity: 'CRITICAL' }), true).justification).toBeUndefined();
    expect(applyPolicies([p], ctx({ severity: 'CRITICAL' }), false).justification?.mandatory).toBe(true);
  });

  it('현재 사용자 동적 값', () => {
    const p = policy('note=javascript:gs.getUserID()', [action('severity', { read_only: 'true' })]);
    expect(applyPolicies([p], ctx({ note: 'u1' }), false).severity?.readOnly).toBe(true);
  });
});

describe('fieldState 우선 규칙 (P-08 §7)', () => {
  it('ACL·딕셔너리 읽기전용은 해제할 수 없고 필수 표시·검사에서 빠진다', () => {
    const acl = info({ can_write: false, mandatory: true });
    expect(fieldState(acl, null, false, { readOnly: false, mandatory: true }, { readOnly: false })).toEqual({
      visible: true,
      mandatory: false,
      readOnly: true,
    });
    const dict = info({ read_only: true });
    expect(fieldState(dict, 'x', false, { readOnly: false }, undefined).readOnly).toBe(true);
    expect(fieldState(info(), 'x', true, { readOnly: false }, undefined).readOnly).toBe(true);
  });

  it('딕셔너리 필수는 해제할 수 없다', () => {
    expect(fieldState(info({ mandatory: true }), 'x', false, { mandatory: false }, { mandatory: false }).mandatory).toBe(true);
  });

  it('필수이면서 빈 필드는 숨김·읽기전용 지정을 무시한다', () => {
    expect(fieldState(info(), '', false, { mandatory: true, visible: false, readOnly: true }, undefined)).toEqual({
      visible: true,
      mandatory: true,
      readOnly: false,
    });
    // 값이 있으면 지정대로
    expect(fieldState(info(), 'v', false, { mandatory: true, visible: false, readOnly: true }, undefined)).toEqual({
      visible: false,
      mandatory: true,
      readOnly: true,
    });
  });

  it('스크립트(form.setX)가 정책을 덮어쓴다', () => {
    expect(fieldState(info(), 'v', false, { visible: false }, { visible: true }).visible).toBe(true);
    expect(fieldState(info(), 'v', false, { readOnly: true }, {}).readOnly).toBe(true);
  });
});

describe('딕셔너리 필수', () => {
  it('기본값이 빈 문자열인 필드는 필수로 보지 않는다 (서버 규칙과 같음)', () => {
    expect(isMandatory(info({ mandatory: true }))).toBe(true);
    expect(isMandatory(info({ mandatory: true, default_value: '' }))).toBe(false);
  });
});

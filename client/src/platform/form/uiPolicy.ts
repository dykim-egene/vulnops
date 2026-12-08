import { isMandatory } from '../fields/types';
import type { FieldValue } from '../../api/table';
import type { FieldInfo, PolicyFlag, UiPolicy } from '../../api/ui';
import { tryParseQuery } from '../query/encodedQuery';
import { evaluateQuery, type EvalContext } from '../query/evaluate';
import { isWritable } from './formState';

/** 정책·스크립트가 지정한 필드 상태 (지정 안 한 항목은 undefined) */
export interface FieldOverride {
  visible?: boolean;
  mandatory?: boolean;
  readOnly?: boolean;
}

/** 폼이 위젯에 넘기는 최종 상태 */
export interface FieldState {
  visible: boolean;
  mandatory: boolean;
  readOnly: boolean;
}

const flag = (f: PolicyFlag, reverse: boolean): boolean | undefined => {
  if (f === 'leave') return undefined;
  const v = f === 'true';
  return reverse ? !v : v;
};

/**
 * UI Policy 적용 (P-08 §7). 정책은 서버가 order 오름차순으로 주므로 뒤의 정책이 같은 필드를 덮어쓴다.
 * 조건 참 → 액션, 거짓 → `reverse_if_false`면 반대 값(`leave` 무시), 아니면 아무것도 하지 않는다.
 *
 * @param loadOnly 로드 직후(아직 값이 바뀐 적 없음)에는 `on_load=true` 정책만
 */
export function applyPolicies(policies: UiPolicy[], ctx: EvalContext, loadOnly: boolean): Record<string, FieldOverride> {
  const out: Record<string, FieldOverride> = {};
  for (const p of policies) {
    if (loadOnly && !p.on_load) continue;
    const query = tryParseQuery(p.conditions ?? '');
    // 서버가 저장 시 검사하므로 해석 불가는 예외 상황: 정책을 건너뛴다
    if (!query) {
      console.warn(`Cannot interpret the conditions of UI Policy '${p.short_description}'`);
      continue;
    }
    const matched = evaluateQuery(query, ctx);
    if (!matched && !p.reverse_if_false) continue;
    const reverse = !matched;
    for (const a of p.actions) {
      const o = (out[a.field] ??= {});
      const visible = flag(a.visible, reverse);
      const mandatory = flag(a.mandatory, reverse);
      const readOnly = flag(a.read_only, reverse);
      if (visible !== undefined) o.visible = visible;
      if (mandatory !== undefined) o.mandatory = mandatory;
      if (readOnly !== undefined) o.readOnly = readOnly;
    }
  }
  return out;
}

const isEmpty = (v: FieldValue | undefined) => v === null || v === undefined || (typeof v === 'string' && v.trim() === '');

/**
 * 최종 필드 상태. 정책 → 스크립트(`form.setX`, 나중이 이김) 순으로 겹친 뒤 §7 우선 규칙을 적용한다.
 *  1. ACL·딕셔너리 읽기전용(또는 폼 전체 읽기전용)은 해제 불가
 *  2. 딕셔너리 필수는 해제 불가
 *  3. 필수이면서 값이 빈 필드는 숨김·읽기전용 지정 무시 (1의 읽기전용은 유지)
 *  4. 1로 쓸 수 없는 필드는 필수 표시·검사 제외 (서버가 판단)
 */
export function fieldState(
  info: FieldInfo,
  value: FieldValue | undefined,
  readOnlyForm: boolean,
  policy: FieldOverride | undefined,
  script: FieldOverride | undefined,
): FieldState {
  const locked = readOnlyForm || !isWritable(info);
  const merged: FieldOverride = { ...policy, ...stripUndefined(script) };
  let mandatory = isMandatory(info) || merged.mandatory === true;
  let visible = merged.visible ?? true;
  let readOnly = locked || merged.readOnly === true;
  if (locked) mandatory = false;
  if (mandatory && isEmpty(value) && info.type !== 'boolean') {
    visible = true;
    readOnly = locked;
  }
  return { visible, mandatory, readOnly };
}

function stripUndefined(o: FieldOverride | undefined): FieldOverride {
  if (!o) return {};
  const out: FieldOverride = {};
  if (o.visible !== undefined) out.visible = o.visible;
  if (o.mandatory !== undefined) out.mandatory = o.mandatory;
  if (o.readOnly !== undefined) out.readOnly = o.readOnly;
  return out;
}

/** 폼의 모든 필드 상태 */
export function fieldStates(
  fields: Record<string, FieldInfo>,
  values: Record<string, FieldValue>,
  readOnlyForm: boolean,
  policy: Record<string, FieldOverride>,
  script: Record<string, FieldOverride>,
): Record<string, FieldState> {
  const out: Record<string, FieldState> = {};
  for (const [name, info] of Object.entries(fields)) {
    out[name] = fieldState(info, values[name], readOnlyForm, policy[name], script[name]);
  }
  return out;
}

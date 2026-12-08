import type { FieldValue } from '../../api/table';
import type { FieldInfo } from '../../api/ui';
import type { DateSettings } from '../../shared/format/datetime';

/** 모든 필드 위젯이 같은 props를 받는다 (P-08 §6.3). 상태(readOnly·mandatory·message)는 폼이 계산해 넘긴다. */
export interface FieldWidgetProps {
  /** 입력 요소 id (라벨 `htmlFor`) */
  id: string;
  /** 딕셔너리 element */
  name: string;
  info: FieldInfo;
  value: FieldValue;
  /** 참조·choice 표시값 */
  display: string;
  readOnly: boolean;
  mandatory: boolean;
  invalid: boolean;
  /** 오류 메시지 요소 id (`aria-describedby`) */
  describedBy?: string;
  /** 필드 오류 메시지 (script 필드는 `line L, column C: …`를 편집기 마커로도 표시) */
  message?: string;
  /** 폼 전체 값 (`attributes.dependent` 대상 테이블 결정용) */
  values: Record<string, FieldValue>;
  /** 날짜·시간 표시 설정 */
  dates: DateSettings;
  onChange: (value: FieldValue, display?: string) => void;
}

/** 공통 입력 속성 */
export function inputProps(p: FieldWidgetProps) {
  return {
    id: p.id,
    name: p.name,
    'aria-required': p.mandatory || undefined,
    'aria-invalid': p.invalid || undefined,
    'aria-describedby': p.describedBy,
  } as const;
}

export const asText = (v: FieldValue): string => {
  if (v === null || v === undefined) return '';
  if (typeof v === 'object') return JSON.stringify(v, null, 2);
  return String(v);
};

/** 딕셔너리 기준 필수. 기본값이 빈 문자열이면 빈 값이 정상 값이다 (서버 RecordValidator와 같은 규칙, 예: 테이블 라벨의 element) */
export const isMandatory = (info: FieldInfo) => info.mandatory && info.default_value !== '';

/** 원본 값과 표시값(번역)이 다를 수 있는 타입 (P-19) */
export const isTranslated = (info: FieldInfo | undefined) => info?.type.startsWith('translated_') ?? false;

/** `attributes.dependent` 필드 값에서 대상 테이블 (값이 `table.field`면 앞부분, P-08 §4) */
export function dependentTable(p: Pick<FieldWidgetProps, 'info' | 'values'>): string | null {
  const dep = p.info.attributes.dependent;
  if (!dep) return null;
  const raw = asText(p.values[dep] ?? null).trim();
  const table = raw.split('.')[0] ?? '';
  return /^[a-z][a-z0-9_]{0,79}$/.test(table) ? table : null;
}

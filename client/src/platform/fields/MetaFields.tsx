import { useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { queryValues } from '../../api/table';
import { t } from '../../shared/i18n';
import { useListBundle } from '../list/queries';
import { FilterBuilder } from '../query/FilterBuilder';
import { completeConditions, serializeQuery, tryParseQuery, type ParsedQuery } from '../query/encodedQuery';
import styles from './fields.module.css';
import { asText, dependentTable, inputProps, type FieldWidgetProps } from './types';
import { ReadOnlyText, TextField } from './widgets';

/**
 * conditions: 조건 빌더 (리스트 필터와 같은 컴포넌트). 대상 테이블은 `attributes.dependent` 필드 값.
 * 대상이 없거나 조건을 해석할 수 없으면 원문 입력 (P-08 §6.3).
 */
export function ConditionsField(p: FieldWidgetProps) {
  const table = dependentTable(p);
  const text = asText(p.value);
  // 빌더의 미완성 행은 값에 넣지 않고 여기서만 들고 있는다. 원문을 직접 고치면 draft는 버려진다.
  const [draft, setDraft] = useState<ParsedQuery | null>(null);
  const toText = (q: ParsedQuery) => serializeQuery(completeConditions(q));
  const builderValue = draft && toText(draft) === text ? draft : tryParseQuery(text);
  if (p.readOnly) return <ReadOnlyText {...p} display={text} />;
  return (
    <div className={styles.raw}>
      {table && builderValue && (
        <FilterBuilder
          table={table}
          value={builderValue}
          onChange={(next) => {
            setDraft(next);
            p.onChange(toText(next));
          }}
        />
      )}
      <input
        {...inputProps(p)}
        className={`${styles.input} ${styles.code}`}
        type="text"
        aria-label={t('field.conditionsRaw')}
        value={text}
        onChange={(e) => p.onChange(e.target.value)}
      />
    </div>
  );
}

/** `widget=table_name`: 테이블 이름 입력 + 딕셔너리 테이블 목록 제안 */
export function TableNameField(p: FieldWidgetProps) {
  const listId = useId();
  const { data } = useQuery({
    queryKey: ['table', 'sys_db_object', 'ORDERBYname', ['name', 'label'], 1000, 0],
    queryFn: () => queryValues('sys_db_object', { query: 'ORDERBYname', fields: ['name', 'label'], limit: 1000 }),
    enabled: !p.readOnly,
    staleTime: 60_000,
  });
  if (p.readOnly) return <ReadOnlyText {...p} />;
  return (
    <>
      <input
        {...inputProps(p)}
        className={styles.input}
        type="text"
        list={listId}
        autoComplete="off"
        value={asText(p.value)}
        onChange={(e) => p.onChange(e.target.value)}
      />
      <datalist id={listId}>
        {(data?.rows ?? []).map((r) => (
          <option key={asText(r.name ?? null)} value={asText(r.name ?? null)}>
            {asText(r.label ?? null)}
          </option>
        ))}
      </datalist>
    </>
  );
}

/**
 * `widget=field_name`: `dependent` 테이블의 필드 이름 제안. 상속한 부모 필드까지 보이도록 리스트 번들의
 * `available_fields`(상속 체인 + 필드 ACL 반영)를 쓴다. 번들을 못 읽으면 제안 없이 입력만.
 */
export function FieldNameField(p: FieldWidgetProps) {
  const listId = useId();
  const table = dependentTable(p);
  const { data } = useListBundle(!p.readOnly && table ? table : null);
  if (p.readOnly || !table) return <TextField {...p} />;
  return (
    <>
      <input
        {...inputProps(p)}
        className={styles.input}
        type="text"
        list={listId}
        autoComplete="off"
        value={asText(p.value)}
        onChange={(e) => p.onChange(e.target.value)}
      />
      <datalist id={listId}>
        {(data?.available_fields ?? []).map((f) => (
          <option key={f.field} value={f.field}>
            {f.label}
          </option>
        ))}
      </datalist>
    </>
  );
}

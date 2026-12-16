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
  // `$`로 시작하는 계산 컬럼은 필드가 아니다. `attributes.field_types`가 있으면 그 타입만 제안한다
  const type = p.info.attributes.field_types;
  const fields = (data?.available_fields ?? []).filter((f) => !f.field.startsWith('$') && (!type || f.type === type));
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
        {fields.map((f) => (
          <option key={f.field} value={f.field}>
            {f.label}
          </option>
        ))}
      </datalist>
    </>
  );
}

/** 쉼표로 나눈 값 → 목록 (빈 값 제외) */
export const splitNames = (text: string): string[] =>
  text
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s !== '');

/**
 * `widget=name_list`: 쉼표로 구분한 이름 목록을 하나씩 더하고 뺀다 (P-12 §B.3.2). 제안은
 * `list_table`·`list_field` 속성이 있으면 그 테이블의 값(읽기 ACL은 서버가 적용), 없으면 `dependent` 테이블의 필드 이름.
 * 값은 이름 그대로 저장한다 (이관을 위해 sys_id를 쓰지 않는다).
 */
export function NameListField(p: FieldWidgetProps) {
  const listId = useId();
  const [text, setText] = useState('');
  const items = splitNames(asText(p.value));
  const listTable = p.info.attributes.list_table;
  const listField = p.info.attributes.list_field;
  const fieldsOf = listTable ? null : dependentTable(p);
  const search = text.replaceAll('^', '').trim();
  const values = useQuery({
    queryKey: ['table', listTable, `${listField}STARTSWITH${search}^ORDERBY${listField}`, [listField], 20, 0],
    queryFn: () =>
      queryValues(listTable ?? '', {
        query: `${listField}STARTSWITH${search}^ORDERBY${listField}`,
        fields: [listField ?? ''],
        limit: 20,
      }),
    enabled: !p.readOnly && !!listTable && !!listField,
    staleTime: 30_000,
  });
  const bundle = useListBundle(!p.readOnly && fieldsOf ? fieldsOf : null);
  if (p.readOnly) return <ReadOnlyText {...p} display={items.join(', ')} />;
  const options: { value: string; label?: string }[] = listTable
    ? (values.data?.rows ?? []).map((r) => ({ value: asText(r[listField ?? ''] ?? null) }))
    : (bundle.data?.available_fields ?? []).filter((f) => !f.field.startsWith('$')).map((f) => ({ value: f.field, label: f.label }));
  const save = (next: string[]) => p.onChange(next.join(', '));
  const add = () => {
    const name = text.trim();
    if (name !== '' && !name.includes(',') && !items.includes(name)) save([...items, name]);
    setText('');
  };
  return (
    <div className={styles.nameList}>
      {items.length > 0 && (
        <ul className={styles.nameItems}>
          {items.map((name) => (
            <li key={name}>
              <span>{name}</span>
              <button
                type="button"
                aria-label={t('field.nameList.remove', { name })}
                onClick={() => save(items.filter((x) => x !== name))}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
      <input
        {...inputProps(p)}
        className={styles.input}
        type="text"
        list={listId}
        autoComplete="off"
        placeholder={t('field.nameList.placeholder')}
        value={text}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            e.preventDefault();
            add();
          }
        }}
      />
      <button type="button" onClick={add} disabled={text.trim() === ''}>
        {t('field.nameList.add')}
      </button>
      <datalist id={listId}>
        {options
          .filter((o) => !items.includes(o.value))
          .map((o) => (
            <option key={o.value} value={o.value}>
              {o.label}
            </option>
          ))}
      </datalist>
    </div>
  );
}

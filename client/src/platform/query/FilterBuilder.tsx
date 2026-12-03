import { useQuery } from '@tanstack/react-query';
import { useId, useState, type ReactNode } from 'react';
import { fetchTimeZone } from '../../api/navigation';
import type { FilterField } from '../../api/ui';
import { localDateTimeToQuery, queryDateTimeToLocal } from '../../shared/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import { ReferenceField } from '../fields/ReferenceField';
import { useListBundle } from '../list/queries';
import { isUnary, type Condition, type Operator, type ParsedQuery } from './encodedQuery';
import styles from './FilterBuilder.module.css';

/** dot-walk 최대 단계 (P-03 §6) */
const MAX_HOPS = 3;
const WALK = '__walk__:';

const STRING_OPS: Operator[] = ['=', '!=', 'LIKE', 'NOT LIKE', 'STARTSWITH', 'ENDSWITH', 'IN', 'ISEMPTY', 'ISNOTEMPTY'];
const ORDERED_OPS: Operator[] = ['=', '!=', '<', '<=', '>', '>=', 'BETWEEN', 'ISEMPTY', 'ISNOTEMPTY'];
const CHOICE_OPS: Operator[] = ['=', '!=', 'IN', 'NOT IN', 'ISEMPTY', 'ISNOTEMPTY'];
const REFERENCE_OPS: Operator[] = ['=', '!=', 'ISEMPTY', 'ISNOTEMPTY'];
const BOOLEAN_OPS: Operator[] = ['=', '!='];

/** 필드 타입별 연산자 (P-09 §7.4) */
export function operatorsFor(field: Pick<FilterField, 'type' | 'choices'> | undefined): Operator[] {
  if (!field) return STRING_OPS;
  switch (field.type) {
    case 'boolean':
      return BOOLEAN_OPS;
    case 'reference':
      return REFERENCE_OPS;
    case 'choice':
      return CHOICE_OPS;
    case 'integer':
    case 'long':
    case 'decimal':
    case 'glide_date_time':
    case 'glide_date':
      return field.choices ? CHOICE_OPS : ORDERED_OPS;
    default:
      return field.choices ? CHOICE_OPS : STRING_OPS;
  }
}

const opLabel = (op: Operator) => t(`op.${op}` as MessageKey);

interface FilterBuilderProps {
  table: string;
  value: ParsedQuery;
  onChange: (next: ParsedQuery) => void;
  /** 리스트에서는 [실행] 버튼 표시 */
  onRun?: () => void;
}

/**
 * Encoded Query 조건 빌더 (P-09 §7.4). 행 = (필드, 연산자, 값), 행 간 AND/OR, `^NQ` 묶음.
 * reference 필드는 ▸로 대상 테이블 필드까지 펼친다 (최대 3단계). 결과는 호출자가 직렬화한다.
 */
export function FilterBuilder({ table, value, onChange, onRun }: FilterBuilderProps) {
  const groups = value.groups.length > 0 ? value.groups : [[]];

  const setGroups = (next: Condition[][]) => onChange({ ...value, groups: next.filter((g) => g.length > 0) });
  const update = (gi: number, ci: number, c: Condition) =>
    setGroups(groups.map((g, i) => (i === gi ? g.map((x, j) => (j === ci ? c : x)) : g)));
  const remove = (gi: number, ci: number) => setGroups(groups.map((g, i) => (i === gi ? g.filter((_, j) => j !== ci) : g)));
  const add = (gi: number, or: boolean) =>
    setGroups(groups.map((g, i) => (i === gi ? [...g, { field: '', operator: '=', value: '', or: or && g.length > 0 }] : g)));
  const addGroup = () => setGroups([...groups, [{ field: '', operator: '=', value: '', or: false }]]);

  return (
    <div className={styles.builder} role="group" aria-label={t('filter.title')}>
      {groups.map((group, gi) => (
        <fieldset key={gi} className={styles.group}>
          {groups.length > 1 && <legend>{t('filter.group', { n: gi + 1 })}</legend>}
          {group.map((c, ci) => (
            <ConditionRow
              key={ci}
              table={table}
              condition={c}
              first={ci === 0}
              onChange={(next) => update(gi, ci, next)}
              onRemove={() => remove(gi, ci)}
            />
          ))}
          <div className={styles.actions}>
            <button type="button" onClick={() => add(gi, false)}>
              {t('filter.addAnd')}
            </button>
            {group.length > 0 && (
              <button type="button" onClick={() => add(gi, true)}>
                {t('filter.addOr')}
              </button>
            )}
          </div>
        </fieldset>
      ))}
      <div className={styles.actions}>
        <button type="button" onClick={addGroup}>
          {t('filter.addGroup')}
        </button>
        <button type="button" onClick={() => onChange({ ...value, groups: [] })}>
          {t('filter.clear')}
        </button>
        {onRun && (
          <button type="button" className={styles.primary} onClick={onRun}>
            {t('filter.run')}
          </button>
        )}
      </div>
    </div>
  );
}

function ConditionRow({
  table,
  condition,
  first,
  onChange,
  onRemove,
}: {
  table: string;
  condition: Condition;
  first: boolean;
  onChange: (c: Condition) => void;
  onRemove: () => void;
}) {
  const id = useId();
  return (
    <div className={styles.row}>
      <span className={styles.joiner}>{first ? '' : condition.or ? t('filter.or') : t('filter.and')}</span>
      <PathPicker
        id={id}
        table={table}
        segments={condition.field === '' ? [] : condition.field.split('.')}
        depth={0}
        onPath={(path) => onChange({ ...condition, field: path, operator: '=', value: '' })}
        renderLeaf={(meta) => <OperatorAndValue meta={meta} condition={condition} onChange={onChange} />}
      />
      <button type="button" className={styles.remove} aria-label={t('filter.remove')} onClick={onRemove}>
        ×
      </button>
    </div>
  );
}

/** 경로 한 단계 선택. reference면 ▸로 다음 테이블 필드 선택을 이어 붙인다 */
function PathPicker({
  id,
  table,
  segments,
  depth,
  onPath,
  renderLeaf,
}: {
  id: string;
  table: string;
  segments: string[];
  depth: number;
  onPath: (path: string) => void;
  renderLeaf: (meta: FilterField) => ReactNode;
}) {
  const { data } = useListBundle(table);
  const fields = data?.filter_fields ?? [];
  const [current = '', ...rest] = segments;
  const meta = fields.find((f) => f.field === current);
  const walking = meta?.reference && segments.length > 1;

  return (
    <>
      <select
        id={depth === 0 ? id : undefined}
        aria-label={t('filter.field')}
        className={styles.select}
        value={walking ? `${WALK}${current}` : current}
        onChange={(e) => {
          const v = e.target.value;
          onPath(v.startsWith(WALK) ? `${v.slice(WALK.length)}.` : v);
        }}
      >
        <option value="">{t('field.choose')}</option>
        {current !== '' && !meta && <option value={current}>{current}</option>}
        {fields.map((f) => (
          <option key={f.field} value={f.field}>
            {f.label}
          </option>
        ))}
        {depth < MAX_HOPS &&
          fields
            .filter((f) => f.reference)
            .map((f) => (
              <option key={`${WALK}${f.field}`} value={`${WALK}${f.field}`}>
                {t('filter.walk', { label: f.label })}
              </option>
            ))}
      </select>
      {walking && meta?.reference ? (
        <PathPicker
          id={id}
          table={meta.reference}
          segments={rest[0] === '' ? [] : rest}
          depth={depth + 1}
          onPath={(path) => onPath(`${current}.${path}`)}
          renderLeaf={renderLeaf}
        />
      ) : meta ? (
        renderLeaf(meta)
      ) : null}
    </>
  );
}

function OperatorAndValue({
  meta,
  condition,
  onChange,
}: {
  meta: FilterField;
  condition: Condition;
  onChange: (c: Condition) => void;
}) {
  // URL을 직접 고친 경우처럼 타입에 맞지 않는 연산자도 실제로 실행될 값을 그대로 보여 준다 (다른 연산자로 보이면 오해)
  const allowed = operatorsFor(meta);
  const ops = allowed.includes(condition.operator) ? allowed : [condition.operator, ...allowed];
  const operator = condition.operator;
  return (
    <>
      <select
        aria-label={t('filter.operator')}
        className={styles.select}
        value={operator}
        onChange={(e) => onChange({ ...condition, operator: e.target.value as Operator, value: '' })}
      >
        {ops.map((op) => (
          <option key={op} value={op}>
            {opLabel(op)}
          </option>
        ))}
      </select>
      {!isUnary(operator) && (
        <ValueInput meta={meta} operator={operator} value={condition.value} onChange={(v) => onChange({ ...condition, operator, value: v })} />
      )}
    </>
  );
}

function ValueInput({
  meta,
  operator,
  value,
  onChange,
}: {
  meta: FilterField;
  operator: Operator;
  value: string;
  onChange: (v: string) => void;
}) {
  const id = useId();
  const single = operator === '=' || operator === '!=';
  if (meta.type === 'boolean') {
    return (
      <select aria-label={t('filter.value')} className={styles.select} value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">{t('field.choose')}</option>
        <option value="true">{t('common.true')}</option>
        <option value="false">{t('common.false')}</option>
      </select>
    );
  }
  if (meta.choices && single) {
    return (
      <select aria-label={t('filter.value')} className={styles.select} value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">{t('field.choose')}</option>
        {meta.choices.map((c) => (
          <option key={c.value} value={c.value}>
            {c.label}
          </option>
        ))}
      </select>
    );
  }
  if (meta.type === 'reference' && single) {
    return (
      <ReferenceField
        id={id}
        name={meta.field}
        info={{
          label: meta.label,
          type: 'reference',
          mandatory: false,
          read_only: false,
          max_length: null,
          choices: null,
          reference: meta.reference,
          reference_display: meta.reference_display,
          attributes: {},
          default_value: null,
          auto_number: false,
          can_read: true,
          can_write: true,
        }}
        value={value}
        display=""
        readOnly={false}
        mandatory={false}
        invalid={false}
        values={{}}
        timeZone="UTC"
        onChange={(v) => onChange(v === null ? '' : String(v))}
      />
    );
  }
  if (meta.type === 'glide_date_time') {
    return <DateTimeValueInput key={operator} operator={operator} value={value} onChange={onChange} />;
  }
  const placeholder = meta.type === 'glide_date' ? 'YYYY-MM-DD' : operator === 'BETWEEN' ? 'a@b' : undefined;
  return (
    <input
      aria-label={t('filter.value')}
      className={styles.input}
      type="text"
      value={value}
      placeholder={placeholder}
      onChange={(e) => onChange(e.target.value)}
    />
  );
}

/**
 * 날짜시간 필터 값: 화면은 사용자 TZ로 입력·표시하고, 조건 값은 UTC(`YYYY-MM-DD HH:mm:ss`)로 바꿔 넣는다
 * (CLAUDE.md §6 "UTC 저장, 화면에서만 사용자 TZ"). 입력 중인 미완성 값은 그대로 두어 실행 시 서버가 알린다.
 */
function DateTimeValueInput({ operator, value, onChange }: { operator: Operator; value: string; onChange: (v: string) => void }) {
  const timeZone = useQuery({ queryKey: ['ui', 'timeZone'], queryFn: fetchTimeZone, staleTime: Infinity }).data ?? 'UTC';
  const between = operator === 'BETWEEN';
  const toLocal = (v: string) => (between ? v.split('@').map((x) => queryDateTimeToLocal(x, timeZone)).join('@') : queryDateTimeToLocal(v, timeZone));
  // 사용자가 입력한 원문. 조건 값이 밖에서 바뀌면(초기화 등) 그 값을 표시한다
  const [draft, setDraft] = useState<{ text: string; value: string } | null>(null);
  const text = draft && draft.value === value ? draft.text : toLocal(value);
  return (
    <input
      aria-label={t('filter.value')}
      className={styles.input}
      type="text"
      value={text}
      placeholder={`YYYY-MM-DD HH:mm:ss (${timeZone})${between ? ' @ …' : ''}`}
      onChange={(e) => {
        const next = e.target.value;
        const parts = between ? next.split('@') : [next];
        const converted = parts.map((x) => localDateTimeToQuery(x.trim(), timeZone));
        const v = converted.every((x) => x !== null) ? converted.join('@') : next;
        setDraft({ text: next, value: v });
        onChange(v);
      }}
    />
  );
}

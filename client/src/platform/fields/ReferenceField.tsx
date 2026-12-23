import { useQuery } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useId, useState } from 'react';
import { Link } from 'react-router';
import { queryValues } from '../../api/table';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import styles from './fields.module.css';
import { asText, inputProps, type FieldWidgetProps } from './types';

const DEBOUNCE_MS = 250;
const LIMIT = 10;

interface Option {
  sysId: string;
  label: string;
}

/**
 * reference: 대상 테이블 표시 필드 `LIKE` 자동완성 10건 (250ms 디바운스, 대상 read ACL은 서버가 적용) + 대상 레코드 열기 링크.
 * 값은 sys_id, 화면에는 표시값.
 */
export function ReferenceField(p: FieldWidgetProps) {
  const target = p.info.reference;
  const displayField = p.info.reference_display;
  const sysId = asText(p.value);
  const [text, setText] = useState<string | null>(null);
  // 입력이 멈춘 뒤(디바운스)의 검색어. 조회는 TanStack Query로 (응답 순서·취소·캐시를 쿼리 키가 맡는다)
  const [debounced, setDebounced] = useState('');
  const [activeFor, setActiveFor] = useState({ query: '', index: -1 });
  const listId = useId();
  const shown = text ?? (p.display || sysId);

  useEffect(() => {
    if (text === null) return;
    const handle = setTimeout(() => setDebounced(text.trim()), DEBOUNCE_MS);
    return () => clearTimeout(handle);
  }, [text]);

  const searching = text !== null && !!target && !!displayField;
  const settled = text !== null && debounced === text.trim();
  const query = `${debounced ? `${displayField}LIKE${debounced.replaceAll('^', '^^')}^` : ''}ORDERBY${displayField}`;
  const fields = ['sys_id', displayField ?? ''];
  const search = useQuery({
    queryKey: ['table', target, query, fields, LIMIT],
    queryFn: () => queryValues(target ?? '', { query, fields, limit: LIMIT }),
    enabled: searching && settled,
    staleTime: 30_000,
  });
  const options: Option[] =
    search.data?.rows.map((r) => ({ sysId: asText(r.sys_id ?? null), label: asText(r[displayField ?? ''] ?? null) })) ?? [];
  // 값을 고르거나 Esc·포커스 이탈로 text가 null이 되면 닫힌다. 늦게 온 응답이 다시 열지 않는다
  const open = searching && settled && (search.isSuccess || search.isError);
  const active = activeFor.query === query ? activeFor.index : -1;
  const setActive = (update: (i: number) => number) => setActiveFor({ query, index: update(active) });

  const choose = (o: Option) => {
    p.onChange(o.sysId, o.label);
    setText(null);
  };

  if (p.readOnly) {
    return (
      <span className={styles.inline}>
        <output id={p.id} className={styles.readOnly} aria-describedby={p.describedBy}>
          {p.display || sysId}
        </output>
        <OpenLink table={target} sysId={sysId} label={p.info.label} />
      </span>
    );
  }

  return (
    <span className={styles.reference}>
      <input
        {...inputProps(p)}
        className={styles.input}
        type="text"
        role="combobox"
        autoComplete="off"
        aria-autocomplete="list"
        aria-expanded={open}
        aria-controls={listId}
        aria-label={t('field.referenceSearch', { label: p.info.label })}
        value={shown}
        onChange={(e) => {
          setText(e.target.value);
          if (e.target.value === '') p.onChange(null, '');
        }}
        onBlur={() => {
          // 선택하지 않고 떠나면 원래 표시값으로
          setTimeout(() => setText(null), 150);
        }}
        onKeyDown={(e) => {
          if (!open) return;
          if (e.key === 'ArrowDown') {
            e.preventDefault();
            setActive((i) => Math.min(options.length - 1, i + 1));
          } else if (e.key === 'ArrowUp') {
            e.preventDefault();
            setActive((i) => Math.max(0, i - 1));
          } else if (e.key === 'Enter' && active >= 0 && options[active]) {
            e.preventDefault();
            choose(options[active]);
          } else if (e.key === 'Escape') {
            setText(null);
          }
        }}
      />
      <OpenLink table={target} sysId={sysId} label={p.info.label} />
      {open && (
        <ul id={listId} role="listbox" className={styles.listbox}>
          {options.length === 0 && <li className={styles.muted}>{t('field.referenceNoMatch')}</li>}
          {options.map((o, i) => (
            <li
              key={o.sysId}
              role="option"
              aria-selected={i === active}
              className={i === active ? styles.optionActive : styles.option}
              onMouseDown={(e) => {
                e.preventDefault();
                choose(o);
              }}
            >
              {o.label || o.sysId}
            </li>
          ))}
        </ul>
      )}
    </span>
  );
}

/**
 * 참조 레코드를 앱 셸 폼으로 여는 링크를 보일지. 포털(P-15 §B.2)은 앱 셸 밖이라 끈다.
 * 권한은 서버가 판단하므로 이것은 화면 구성일 뿐이다.
 */
export const ReferenceOpenLinks = createContext(true);

function OpenLink({ table, sysId, label }: { table: string | null; sysId: string; label: string }) {
  const enabled = useContext(ReferenceOpenLinks);
  if (!enabled || !table || !isSysId(sysId)) return null;
  return (
    <Link to={appPaths.record(table, sysId)} className={styles.openLink} aria-label={t('field.openReference', { label })}>
      ↗
    </Link>
  );
}

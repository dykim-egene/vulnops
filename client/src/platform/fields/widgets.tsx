import { lazy, Suspense, useState } from 'react';
import { formatDateTime, isServerDateTime } from '../../shared/datetime';
import { t } from '../../shared/i18n';
import { SafeHtml } from '../../shared/SafeHtml';
import { toSafeLink } from '../../shared/url';
import styles from './fields.module.css';
import { asText, inputProps, isTranslated, type FieldWidgetProps } from './types';

/** 번역 필드는 읽기전용일 때만 번역된 표시값을 보여 준다. 편집은 항상 원문 (P-19) */
const shownText = (p: FieldWidgetProps) => (p.readOnly && isTranslated(p.info) && p.display ? p.display : asText(p.value));

/** 읽기전용 텍스트 (GUID·sys_class_name·모르는 타입) */
export function ReadOnlyText(p: FieldWidgetProps) {
  return (
    <output id={p.id} className={styles.readOnly} aria-describedby={p.describedBy}>
      {p.display || asText(p.value)}
    </output>
  );
}

/** string: 한 줄, max_length > 255면 여러 줄 */
export function TextField(p: FieldWidgetProps) {
  const multiline = p.info.type === 'translated_text' || (p.info.max_length ?? 0) > 255;
  const common = {
    ...inputProps(p),
    className: styles.input,
    value: shownText(p),
    readOnly: p.readOnly,
    maxLength: p.info.max_length ?? undefined,
  };
  return multiline ? (
    <textarea {...common} rows={3} onChange={(e) => p.onChange(e.target.value)} />
  ) : (
    <input {...common} type="text" onChange={(e) => p.onChange(e.target.value)} />
  );
}

/** url / email: 입력 + (읽기전용 url은 http/https만 링크) */
export function LinkTextField(p: FieldWidgetProps) {
  const text = asText(p.value);
  if (p.readOnly && p.info.type === 'url') {
    const link = toSafeLink(text);
    return link?.kind === 'external' ? (
      <a id={p.id} href={link.href} target="_blank" rel="noopener noreferrer" className={styles.readOnly}>
        {text}
      </a>
    ) : (
      <ReadOnlyText {...p} />
    );
  }
  return (
    <input
      {...inputProps(p)}
      className={styles.input}
      type={p.info.type === 'email' ? 'email' : 'url'}
      value={text}
      readOnly={p.readOnly}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

/** integer / long / decimal: 문자열로 편집 (decimal 정밀도 보존), 저장 시 변환 */
export function NumberField(p: FieldWidgetProps) {
  return (
    <input
      {...inputProps(p)}
      className={styles.input}
      type="text"
      inputMode={p.info.type === 'decimal' ? 'decimal' : 'numeric'}
      value={asText(p.value)}
      readOnly={p.readOnly}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

export function BooleanField(p: FieldWidgetProps) {
  const checked = p.value === true || p.value === 'true';
  return (
    <input
      {...inputProps(p)}
      className={styles.checkbox}
      type="checkbox"
      checked={checked}
      disabled={p.readOnly}
      onChange={(e) => p.onChange(e.target.checked)}
    />
  );
}

/** choice: "-- 없음 --"(필수면 제외), 비활성 값이 현재 값이면 "(비활성)" */
export function ChoiceField(p: FieldWidgetProps) {
  const current = asText(p.value);
  const choices = p.info.choices ?? [];
  const options = choices.filter((c) => !c.inactive || c.value === current);
  const known = options.some((c) => c.value === current);
  if (p.readOnly) {
    const label = choices.find((c) => c.value === current)?.label ?? (p.display || current);
    return <ReadOnlyText {...p} display={label} />;
  }
  return (
    <select {...inputProps(p)} className={styles.input} value={current} onChange={(e) => p.onChange(choiceValue(p.info.type, e.target.value))}>
      {(!p.mandatory || current === '') && <option value="">{t('common.none')}</option>}
      {!known && current !== '' && <option value={current}>{p.display || current}</option>}
      {options.map((c) => (
        <option key={c.value} value={c.value}>
          {c.inactive ? t('field.inactiveChoice', { label: c.label }) : c.label}
        </option>
      ))}
    </select>
  );
}

/** glide_date_time: 사용자 TZ로 표시·입력 (`YYYY-MM-DD HH:mm:ss`), UTC 변환은 폼 저장 시 */
export function DateTimeField(p: FieldWidgetProps) {
  // 폼 값은 서버 ISO(Z·오프셋 포함) 또는 사용자가 입력 중인 문자열. 서버 값이면 TZ로 표시
  const raw = asText(p.value);
  const shown = isServerDateTime(raw) ? formatDateTime(raw, p.timeZone) : raw;
  return (
    <input
      {...inputProps(p)}
      className={styles.input}
      type="text"
      placeholder="YYYY-MM-DD HH:mm:ss"
      value={shown}
      readOnly={p.readOnly}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

export function DateField(p: FieldWidgetProps) {
  return (
    <input
      {...inputProps(p)}
      className={styles.input}
      type="text"
      placeholder="YYYY-MM-DD"
      value={asText(p.value)}
      readOnly={p.readOnly}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

/** script: Monaco는 M5.2. 그 전엔 고정폭 textarea / json: 저장 전 파싱 검사 */
export function CodeField(p: FieldWidgetProps) {
  return (
    <textarea
      {...inputProps(p)}
      className={`${styles.input} ${styles.code}`}
      rows={10}
      spellCheck={false}
      value={asText(p.value)}
      readOnly={p.readOnly}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

/** 편집기 코드는 편집 가능한 html 필드가 있을 때만 로드한다 (P-08 §6.5) */
const RichTextEditor = lazy(() => import('./richtext/RichTextEditor'));

/** html: 읽기는 DOMPurify sanitize 후 표시, 편집은 Tiptap 리치 텍스트 편집기 (지연 로드, 로드 중엔 읽기 표시) */
export function HtmlField(p: FieldWidgetProps) {
  const view = (
    <div id={p.readOnly ? p.id : undefined} aria-describedby={p.describedBy}>
      <SafeHtml html={shownText(p)} className={styles.html} />
    </div>
  );
  if (p.readOnly) return view;
  return (
    <Suspense fallback={view}>
      <RichTextEditor
        id={p.id}
        value={asText(p.value)}
        invalid={p.invalid}
        mandatory={p.mandatory}
        describedBy={p.describedBy}
        onChange={(html) => p.onChange(html)}
      />
    </Suspense>
  );
}

/** password: 쓰기 전용 (값 표시 안 함, "변경" 버튼) */
export function PasswordField(p: FieldWidgetProps) {
  const [editing, setEditing] = useState(false);
  if (!editing || p.readOnly) {
    return (
      <span className={styles.inline}>
        <output id={p.id} className={styles.readOnly}>
          {t('field.passwordSet')}
        </output>
        {!p.readOnly && (
          <button type="button" className={styles.smallButton} onClick={() => setEditing(true)}>
            {t('field.passwordChange')}
          </button>
        )}
      </span>
    );
  }
  return (
    <input
      {...inputProps(p)}
      className={styles.input}
      type="password"
      autoComplete="new-password"
      value={asText(p.value)}
      onChange={(e) => p.onChange(e.target.value)}
    />
  );
}

export function JournalPlaceholder(p: FieldWidgetProps) {
  return (
    <output id={p.id} className={styles.muted}>
      {t('field.journalPending')}
    </output>
  );
}

/** choice 목록이 있는 숫자 필드는 숫자로 돌려준다 (문자열이면 같은 값으로 되돌려도 바뀐 것으로 보여 저장·감사가 생긴다) */
function choiceValue(type: string, value: string): string | number {
  if (value !== '' && (type === 'integer' || type === 'long')) {
    const n = Number(value);
    if (Number.isSafeInteger(n)) return n;
  }
  return value;
}

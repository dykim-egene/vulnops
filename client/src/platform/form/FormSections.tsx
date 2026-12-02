import { createElement } from 'react';
import type { FieldValue } from '../../api/table';
import type { FormBundle, LayoutElement } from '../../api/ui';
import { t } from '../../shared/i18n';
import { HIDDEN_TYPES, widgetFor } from '../fields/registry';
import { isWritable } from './formState';
import styles from './form.module.css';

interface Props {
  bundle: FormBundle;
  values: Record<string, FieldValue>;
  displays: Record<string, string>;
  errors: Record<string, string>;
  /** 저장 권한이 없으면 모든 필드 읽기전용 */
  readOnlyForm: boolean;
  timeZone: string;
  onChange: (name: string, value: FieldValue, display?: string) => void;
}

/** 섹션을 `form-schema.md` 순서대로 세로 배치. 2열은 폭 1024px 미만에서 1열 (CSS) */
export function FormSections({ bundle, values, displays, errors, readOnlyForm, timeZone, onChange }: Props) {
  return (
    <div className={styles.sections}>
      {bundle.layout.sections.map((section) => {
        const elements = section.elements.filter((el) => !('field' in el) || bundle.fields[el.field]);
        if (elements.length === 0) return null;
        return (
          <section key={section.id} className={styles.section} aria-label={section.title ?? undefined}>
            {section.title && <h2>{section.title}</h2>}
            <div className={section.columns === 2 ? styles.grid2 : styles.grid1}>
              {elements.map((el, i) => (
                <Element
                  key={'field' in el ? el.field : `${section.id}-${i}`}
                  el={el}
                  bundle={bundle}
                  values={values}
                  displays={displays}
                  errors={errors}
                  readOnlyForm={readOnlyForm}
                  timeZone={timeZone}
                  onChange={onChange}
                />
              ))}
            </div>
          </section>
        );
      })}
    </div>
  );
}

function Element({ el, bundle, values, displays, errors, readOnlyForm, timeZone, onChange }: Props & { el: LayoutElement }) {
  const spanClass = el.span === 'full' ? styles.full : undefined;
  if (!('field' in el)) {
    if (el.type === 'annotation') {
      // 일반 텍스트로만 렌더링 (HTML 해석 안 함)
      return <p className={`${styles.annotation} ${spanClass ?? ''}`}>{el.text}</p>;
    }
    return <div className={spanClass} aria-hidden="true" />;
  }
  const info = bundle.fields[el.field];
  if (!info || HIDDEN_TYPES.has(info.type)) return null;
  const id = `field-${el.field}`;
  const messageId = `${id}-message`;
  const message = errors[el.field];
  const readOnly = readOnlyForm || !isWritable(info);
  const mandatory = info.mandatory && !readOnly;
  const value = values[el.field] ?? null;
  const autoNumber = info.auto_number && (value === null || value === '');
  return (
    <div className={`${styles.field} ${spanClass ?? ''}`}>
      <label htmlFor={id} className={styles.label}>
        {mandatory && (
          <span className={styles.required} aria-hidden="true">
            *
          </span>
        )}
        {info.label}
      </label>
      <div>
        {autoNumber ? (
          <output id={id} className={styles.muted}>
            {t('form.autoNumber')}
          </output>
        ) : (
          // 위젯은 레지스트리에서 고른 정적 컴포넌트 (렌더마다 새로 만들지 않음)
          createElement(widgetFor(info), {
            id,
            name: el.field,
            info,
            value,
            display: displays[el.field] ?? '',
            readOnly,
            mandatory,
            invalid: !!message,
            describedBy: message ? messageId : undefined,
            values,
            timeZone,
            onChange: (v: FieldValue, d?: string) => onChange(el.field, v, d),
          })
        )}
        {message && (
          <p id={messageId} className={styles.fieldError}>
            {message}
          </p>
        )}
      </div>
    </div>
  );
}

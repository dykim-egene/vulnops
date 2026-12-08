import { createElement } from 'react';
import type { FieldValue } from '../../api/table';
import type { FormBundle, LayoutElement } from '../../api/ui';
import type { DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { GlobeIcon } from '../../shared/icons';
import { HIDDEN_TYPES, widgetFor } from '../fields/registry';
import { isMandatory, isTranslated } from '../fields/types';
import type { Choice } from '../../api/ui';
import { isWritable } from './formState';
import styles from './form.module.css';
import type { FieldState } from './uiPolicy';
import type { FieldMessage } from './useDynamicForm';

interface Props {
  bundle: FormBundle;
  values: Record<string, FieldValue>;
  displays: Record<string, string>;
  errors: Record<string, string>;
  /** 저장 권한이 없으면 모든 필드 읽기전용 */
  readOnlyForm: boolean;
  dates: DateSettings;
  onChange: (name: string, value: FieldValue, display?: string) => void;
  /** UI Policy·Client Script 반영 상태 (없으면 딕셔너리·ACL 기준) */
  states?: Record<string, FieldState>;
  /** Client Script가 조정한 choice 선택지 */
  choicesOf?: (name: string) => Choice[] | null;
  /** Client Script `showFieldMsg` */
  fieldMessages?: Record<string, FieldMessage>;
  /** 번역 필드의 언어별 값 편집 열기. 번역할 수 없는 사용자·새 레코드면 없음 (P-19 §7) */
  onTranslate?: (name: string) => void;
  /** 원문이 저장된 상태인지 (저장한 원문에만 번역을 붙인다) */
  canTranslate?: (name: string) => boolean;
}

/** 섹션을 `form-schema.md` 순서대로 세로 배치. 2열은 폭 1024px 미만에서 1열 (CSS) */
export function FormSections(props: Props) {
  const { bundle, states } = props;
  return (
    <div className={styles.sections}>
      {bundle.layout.sections.map((section) => {
        // 숨긴 필드(UI Policy·스크립트)는 빼고, 남은 요소가 없으면 섹션을 그리지 않는다
        const elements = section.elements.filter(
          (el) => !('field' in el) || (bundle.fields[el.field] && states?.[el.field]?.visible !== false),
        );
        if (elements.length === 0) return null;
        return (
          <section key={section.id} className={styles.section} aria-label={section.title ?? undefined}>
            {section.title && <h2>{section.title}</h2>}
            <div className={section.columns === 2 ? styles.grid2 : styles.grid1}>
              {elements.map((el, i) => (
                <Element key={'field' in el ? el.field : `${section.id}-${i}`} el={el} {...props} />
              ))}
            </div>
          </section>
        );
      })}
    </div>
  );
}

function Element({
  el,
  bundle,
  values,
  displays,
  errors,
  readOnlyForm,
  dates,
  onChange,
  states,
  choicesOf,
  fieldMessages,
  onTranslate,
  canTranslate,
}: Props & { el: LayoutElement }) {
  const spanClass = el.span === 'full' ? styles.full : undefined;
  if (!('field' in el)) {
    if (el.type === 'annotation') {
      // 일반 텍스트로만 렌더링 (HTML 해석 안 함)
      return <p className={`${styles.annotation} ${spanClass ?? ''}`}>{el.text}</p>;
    }
    return <div className={spanClass} aria-hidden="true" />;
  }
  const base = bundle.fields[el.field];
  const state = states?.[el.field];
  if (!base || HIDDEN_TYPES.has(base.type) || state?.visible === false) return null;
  const choices = choicesOf?.(el.field) ?? base.choices;
  const info = choices === base.choices ? base : { ...base, choices };
  const id = `field-${el.field}`;
  const messageId = `${id}-message`;
  const message = errors[el.field];
  const scriptMessage = fieldMessages?.[el.field];
  const readOnly = state ? state.readOnly : readOnlyForm || !isWritable(info);
  const mandatory = state ? state.mandatory : isMandatory(info) && !readOnly;
  const value = values[el.field] ?? null;
  const autoNumber = info.auto_number && (value === null || value === '');
  const translatable = onTranslate && isTranslated(info) && !readOnly;
  const ready = canTranslate?.(el.field) ?? false;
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
      <div className={translatable ? styles.translatable : undefined}>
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
            describedBy: message || scriptMessage ? messageId : undefined,
            message,
            values,
            dates,
            onChange: (v: FieldValue, d?: string) => onChange(el.field, v, d),
          })
        )}
        {translatable && (
          <button
            type="button"
            className={styles.translateButton}
            aria-label={t('translate.open', { field: info.label })}
            title={ready ? t('translate.open', { field: info.label }) : t('translate.saveFirst')}
            disabled={!ready}
            onClick={() => onTranslate(el.field)}
          >
            <GlobeIcon />
          </button>
        )}
        {message ? (
          <p id={messageId} className={styles.fieldError}>
            {message}
          </p>
        ) : (
          scriptMessage && (
            // 스크립트 메시지는 일반 텍스트로만 (P-08 §8.2)
            <p id={messageId} className={scriptMessage.type === 'error' ? styles.fieldError : styles.fieldMessage} data-type={scriptMessage.type}>
              {scriptMessage.text}
            </p>
          )
        )}
      </div>
    </div>
  );
}

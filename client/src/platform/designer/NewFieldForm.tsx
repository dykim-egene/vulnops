import { useState } from 'react';
import { ApiError } from '../../api/http';
import { createRecord, type RecordValues } from '../../api/table';
import { t } from '../../shared/i18n';
import { isTableName } from '../../shared/url';
import styles from './designer.module.css';

/** 디자이너에서 만들 수 있는 필드 타입 (나머지는 딕셔너리 폼에서) */
export const NEW_FIELD_TYPES = ['string', 'integer', 'decimal', 'boolean', 'choice', 'reference', 'glide_date_time', 'glide_date', 'email', 'url', 'script', 'json'] as const;

const ELEMENT = /^[a-z][a-z0-9_]{0,79}$/;

/** [새 필드] → sys_dictionary 생성 (P-08 §10). 이름 규칙·DDL은 서버(P-02)가 검사한다 */
export function NewFieldForm({ table, onCreated, onCancel }: { table: string; onCreated: (element: string) => void; onCancel: () => void }) {
  const [element, setElement] = useState('');
  const [label, setLabel] = useState('');
  const [type, setType] = useState<string>('string');
  const [maxLength, setMaxLength] = useState('100');
  const [reference, setReference] = useState('');
  const [errors, setErrors] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);

  async function submit() {
    const local: string[] = [];
    if (!ELEMENT.test(element)) local.push(t('designer.newFieldBadName'));
    if (label.trim() === '') local.push(t('designer.newFieldNoLabel'));
    if (type === 'reference' && !isTableName(reference)) local.push(t('designer.newFieldNoReference'));
    setErrors(local);
    if (local.length > 0) return;
    const values: RecordValues = { name: table, element, column_label: label.trim(), internal_type: type };
    if (type === 'string') values.max_length = Number(maxLength) || 100;
    if (type === 'reference') values.reference = reference;
    setBusy(true);
    try {
      await createRecord('sys_dictionary', values);
      onCreated(element);
    } catch (e) {
      setErrors(e instanceof ApiError ? (e.errors.length > 0 ? e.errors.map((x) => `${x.field}: ${x.message}`) : [e.message]) : [String(e)]);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form
      className={styles.newField}
      aria-label={t('designer.newField')}
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
    >
      <label className={styles.stack}>
        {t('designer.newFieldName')}
        <input value={element} onChange={(e) => setElement(e.target.value)} required />
      </label>
      <label className={styles.stack}>
        {t('designer.newFieldLabel')}
        <input value={label} onChange={(e) => setLabel(e.target.value)} required />
      </label>
      <label className={styles.stack}>
        {t('designer.newFieldType')}
        <select value={type} onChange={(e) => setType(e.target.value)}>
          {NEW_FIELD_TYPES.map((x) => (
            <option key={x} value={x}>
              {x}
            </option>
          ))}
        </select>
      </label>
      {type === 'string' && (
        <label className={styles.stack}>
          {t('designer.newFieldMaxLength')}
          <input type="number" min={1} max={4000} value={maxLength} onChange={(e) => setMaxLength(e.target.value)} />
        </label>
      )}
      {type === 'reference' && (
        <label className={styles.stack}>
          {t('designer.newFieldReference')}
          <input value={reference} onChange={(e) => setReference(e.target.value)} />
        </label>
      )}
      {errors.length > 0 && (
        <ul role="alert" className={styles.error}>
          {errors.map((x) => (
            <li key={x}>{x}</li>
          ))}
        </ul>
      )}
      <div className={styles.toolbar}>
        <button type="submit" disabled={busy}>
          {t('designer.create')}
        </button>
        <button type="button" onClick={onCancel}>
          {t('designer.cancel')}
        </button>
      </div>
    </form>
  );
}

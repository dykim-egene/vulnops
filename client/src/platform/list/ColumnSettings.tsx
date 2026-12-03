import { useEffect, useRef, useState } from 'react';
import type { ListBundle } from '../../api/ui';
import { t } from '../../shared/i18n';
import styles from './list.module.css';

interface Props {
  bundle: ListBundle;
  isAdmin: boolean;
  onSave: (columns: string[]) => Promise<void>;
  onReset: () => Promise<void>;
  onSaveDefault: (columns: string[]) => Promise<void>;
  onClose: () => void;
}

/** 컬럼 설정 대화상자: 사용 가능 필드 ↔ 선택 컬럼(순서 변경) (P-09 §7.4) */
export function ColumnSettings({ bundle, isAdmin, onSave, onReset, onSaveDefault, onClose }: Props) {
  const [selected, setSelected] = useState<string[]>(bundle.columns.map((c) => c.field));
  const [cursor, setCursor] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const labels = new Map([...bundle.available_fields, ...bundle.columns].map((c) => [c.field, c.label]));
  const available = bundle.available_fields.filter((c) => !selected.includes(c.field));

  useEffect(() => {
    const d = dialog.current;
    if (d && !d.open) {
      if (typeof d.showModal === 'function') d.showModal();
      else d.setAttribute('open', '');
    }
  }, []);

  const move = (delta: number) => {
    if (!cursor) return;
    const i = selected.indexOf(cursor);
    const j = i + delta;
    if (i < 0 || j < 0 || j >= selected.length) return;
    const next = [...selected];
    [next[i], next[j]] = [next[j] as string, next[i] as string];
    setSelected(next);
  };

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      onClose();
    } catch (e) {
      setError(t('columns.saveFailed', { message: e instanceof Error ? e.message : String(e) }));
      setBusy(false);
    }
  };

  return (
    <dialog ref={dialog} className={styles.dialog} aria-labelledby="columns-title" onCancel={onClose}>
      <h2 id="columns-title">{t('columns.title')}</h2>
      <div className={styles.columnsGrid}>
        <label>
          {t('columns.available')}
          <select multiple size={10} aria-label={t('columns.available')} onChange={(e) => setCursor(e.target.value)}>
            {available.map((c) => (
              <option key={c.field} value={c.field}>
                {c.label}
              </option>
            ))}
          </select>
        </label>
        <div className={styles.columnButtons}>
          <button
            type="button"
            onClick={() => cursor && !selected.includes(cursor) && setSelected([...selected, cursor])}
          >
            {t('columns.add')} →
          </button>
          <button type="button" onClick={() => cursor && setSelected(selected.filter((f) => f !== cursor))}>
            ← {t('columns.remove')}
          </button>
          <button type="button" onClick={() => move(-1)}>
            {t('columns.up')}
          </button>
          <button type="button" onClick={() => move(1)}>
            {t('columns.down')}
          </button>
        </div>
        <label>
          {t('columns.selected')}
          <select multiple size={10} aria-label={t('columns.selected')} onChange={(e) => setCursor(e.target.value)}>
            {selected.map((f) => (
              <option key={f} value={f}>
                {labels.get(f) ?? f}
              </option>
            ))}
          </select>
        </label>
      </div>
      {error && <p role="alert">{error}</p>}
      <div className={styles.dialogActions}>
        <button type="button" disabled={busy || selected.length === 0} className={styles.primary} onClick={() => void run(() => onSave(selected))}>
          {t('columns.save')}
        </button>
        <button type="button" disabled={busy} onClick={() => void run(onReset)}>
          {t('columns.reset')}
        </button>
        {isAdmin && (
          <button type="button" disabled={busy || selected.length === 0} onClick={() => void run(() => onSaveDefault(selected))}>
            {t('columns.saveDefault')}
          </button>
        )}
        <button type="button" onClick={onClose}>
          {t('common.cancel')}
        </button>
      </div>
    </dialog>
  );
}

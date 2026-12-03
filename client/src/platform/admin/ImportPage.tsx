import { useState } from 'react';
import { useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { importUpdateSet } from '../../api/updateSet';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import styles from './admin.module.css';

export const MAX_IMPORT_BYTES = 10 * 1024 * 1024;

/** `/app/updateset-import` — 패키지 파일(.json, 10MB) → Import → 원격 세트 폼 (P-08 §9.2) */
export function ImportPage() {
  usePage(t('admin.import.title'));
  const navigate = useNavigate();
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit() {
    if (!file) return;
    setError(null);
    if (!file.name.toLowerCase().endsWith('.json')) {
      setError(t('admin.import.notJson'));
      return;
    }
    if (file.size > MAX_IMPORT_BYTES) {
      setError(t('admin.import.tooLarge'));
      return;
    }
    setBusy(true);
    try {
      const remote = await importUpdateSet(await file.text());
      if (isSysId(remote.sysId)) navigate(appPaths.record('sys_remote_update_set', remote.sysId));
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className={styles.page}>
      <h1>{t('admin.import.title')}</h1>
      <p className={styles.muted}>{t('admin.import.help')}</p>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          void submit();
        }}
      >
        <div className={styles.toolbar}>
          <label>
            {t('admin.import.file')}{' '}
            <input type="file" accept=".json,application/json" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
          </label>
          <button type="submit" disabled={!file || busy}>
            {busy ? t('admin.import.uploading') : t('admin.import.upload')}
          </button>
        </div>
      </form>
      {error && (
        <p role="alert" className={styles.error}>
          {error}
        </p>
      )}
    </section>
  );
}

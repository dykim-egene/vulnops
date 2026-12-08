import { useState } from 'react';
import { ApiError } from '../../api/http';
import { runBackgroundScript, type BackgroundResult } from '../../api/script';
import type { FieldInfo } from '../../api/ui';
import { usePage } from '../../app/shell/usePage';
import { useCurrentUser } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { CodeEditorField } from '../fields/CodeEditorField';
import styles from './admin.module.css';

const SCRIPT_FIELD: FieldInfo = {
  label: 'script',
  type: 'script',
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: { script_api: 'server' },
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

/** `/app/script-background` — 서버 스크립트 실행 (admin, P-06 백그라운드 API와 같은 권한, P-08 §9.2) */
export function BackgroundScriptPage() {
  usePage(t('admin.background.title'));
  const me = useCurrentUser();
  const [script, setScript] = useState('');
  const [result, setResult] = useState<BackgroundResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (me.data && !me.data.roles.includes('admin')) {
    return (
      <section className={styles.page}>
        <h1>{t('admin.background.title')}</h1>
        <p role="alert">{t('form.forbidden')}</p>
      </section>
    );
  }

  async function run() {
    if (!window.confirm(t('admin.background.confirm'))) return;
    setBusy(true);
    setError(null);
    setResult(null);
    try {
      setResult(await runBackgroundScript(script));
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className={styles.page}>
      <h1>{t('admin.background.title')}</h1>
      <p className={styles.muted}>{t('admin.background.warning')}</p>
      <label htmlFor="background-script">{t('admin.background.script')}</label>
      <div className={styles.editor}>
        <CodeEditorField
          id="background-script"
          name="script"
          info={SCRIPT_FIELD}
          value={script}
          display=""
          readOnly={busy}
          mandatory={false}
          invalid={false}
          values={{}}
          dates={DEFAULT_DATE_SETTINGS}
          onChange={(v) => setScript(typeof v === 'string' ? v : '')}
        />
      </div>
      <div className={styles.toolbar}>
        <button type="button" disabled={busy || script.trim() === ''} onClick={() => void run()}>
          {busy ? t('admin.background.running') : t('admin.background.run')}
        </button>
      </div>
      {error && (
        <p role="alert" className={styles.error}>
          {error}
        </p>
      )}
      {result && (
        <div aria-live="polite">
          <h2>{t('admin.background.result')}</h2>
          {result.error ? (
            <pre role="alert" className={`${styles.output} ${styles.error}`}>
              {result.line ? `${result.error} (line ${result.line})` : result.error}
            </pre>
          ) : (
            <pre className={styles.output}>{result.result ?? '∅'}</pre>
          )}
          <p className={styles.muted}>{t('admin.background.duration', { ms: String(result.durationMs) })}</p>
          {result.logs.length > 0 && (
            <>
              <h2>{t('admin.background.logs')}</h2>
              <pre className={styles.output}>{result.logs.map((l) => `[${l.level}] ${l.message}`).join('\n')}</pre>
            </>
          )}
        </div>
      )}
    </section>
  );
}

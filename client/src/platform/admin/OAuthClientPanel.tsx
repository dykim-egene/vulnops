import { useState } from 'react';
import { ApiError } from '../../api/http';
import { issueClientSecret, type IssuedSecret } from '../../api/oauth';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

/**
 * OAuth 클라이언트 secret 발급·재발급 (P-10 §5.2). 평문은 발급 응답에서 한 번만 보여 주고, 패널을 벗어나면 다시 볼 수 없다.
 * 권한(security_admin elevated)은 서버가 판단한다.
 */
export function OAuthClientPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const issued = rawValue(record.secret_issued_on);
  const hasSecret = issued !== null && issued !== undefined && issued !== '';
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [secret, setSecret] = useState<IssuedSecret | null>(null);
  const [copied, setCopied] = useState(false);

  async function issue() {
    if (hasSecret && !window.confirm(t('admin.oauth.rotateConfirm'))) return;
    setBusy(true);
    setError(null);
    setCopied(false);
    try {
      setSecret(await issueClientSecret(sysId));
      onChanged();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }

  async function copy() {
    if (!secret) return;
    await navigator.clipboard.writeText(secret.client_secret);
    setCopied(true);
  }

  return (
    <section className={styles.panel} aria-labelledby="oauth-panel">
      <h2 id="oauth-panel">{t('admin.oauth.title')}</h2>
      <p className={styles.muted}>{hasSecret ? t('admin.oauth.issued') : t('admin.oauth.notIssued')}</p>
      <div className={styles.toolbar}>
        <button type="button" disabled={busy} onClick={() => void issue()}>
          {hasSecret ? t('admin.oauth.rotate') : t('admin.oauth.issue')}
        </button>
      </div>
      {error && (
        <p role="alert" className={styles.error}>
          {error}
        </p>
      )}
      {secret && (
        <div role="status">
          <p className={styles.error}>{t('admin.oauth.showOnce')}</p>
          <label>
            {t('admin.oauth.clientId')}
            <input type="text" readOnly value={secret.client_id} />
          </label>
          <label>
            {t('admin.oauth.clientSecret')}
            <input type="text" readOnly value={secret.client_secret} />
          </label>
          <div className={styles.toolbar}>
            <button type="button" onClick={() => void copy()}>
              {copied ? t('admin.oauth.copied') : t('admin.oauth.copy')}
            </button>
            <button type="button" onClick={() => setSecret(null)}>
              {t('admin.oauth.hide')}
            </button>
          </div>
        </div>
      )}
    </section>
  );
}

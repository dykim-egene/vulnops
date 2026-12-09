import { useMutation, useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { getMailStatus, sendTestEmail, type MailStatus } from '../../api/email';
import { ApiError } from '../../api/http';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

function modeText(s: MailStatus): string {
  if (s.mode !== 'test') return t(s.mode === 'on' ? 'admin.mail.mode.on' : 'admin.mail.mode.off');
  return s.testAddress ? t('admin.mail.mode.test', { address: s.testAddress }) : t('admin.mail.mode.testNoAddress');
}

/** 메일 설정: 실제로 적용되는 발송 방식과 시험 메일 (P-12 §B.8) */
export function MailAccountPanel({ record }: FormExtensionProps) {
  // 저장하면 폼이 레코드를 다시 읽으므로 수정 횟수가 바뀌고, 그때 상태도 다시 읽는다
  const status = useQuery({
    queryKey: ['mail-status', rawValue(record.sys_mod_count), rawValue(record.sys_updated_on)],
    queryFn: getMailStatus,
    staleTime: 0,
  });
  const test = useMutation({ mutationFn: sendTestEmail });

  return (
    <section className={styles.panel} aria-labelledby="mail-panel">
      <h2 id="mail-panel">{t('admin.mail.title')}</h2>
      {status.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {status.data && (
        <>
          <p>{modeText(status.data)}</p>
          {status.data.limitedByEnvironment && <p>{t('admin.mail.limited')}</p>}
          {!status.data.serverReady && <p className={styles.error}>{t('admin.mail.noServer')}</p>}
        </>
      )}
      <div className={styles.toolbar}>
        <button type="button" disabled={test.isPending} onClick={() => test.mutate()}>
          {t('admin.mail.test')}
        </button>
        <span className={styles.muted}>{t('admin.mail.testHint')}</span>
      </div>
      {test.data && (
        <p role="status">
          {t('admin.mail.testQueued')} <Link to={appPaths.record('sys_email', test.data)}>{t('admin.mail.testOpen')}</Link>
        </p>
      )}
      {test.error && (
        <p role="alert" className={styles.error}>
          {test.error instanceof ApiError ? test.error.message : String(test.error)}
        </p>
      )}
    </section>
  );
}

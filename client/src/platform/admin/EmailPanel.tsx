import { useMutation } from '@tanstack/react-query';
import { resendEmail } from '../../api/email';
import { ApiError } from '../../api/http';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

/** 메일: 다시 보내기 (P-12 §B.7). 할 수 있는 상태인지는 서버가 다시 검사한다. */
export function EmailPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const state = String(rawValue(record.state) ?? '');
  const resend = useMutation({ mutationFn: () => resendEmail(sysId), onSuccess: onChanged });
  const canResend = state === 'failed' || state === 'needs_check';

  return (
    <section className={styles.panel} aria-labelledby="email-panel">
      <h2 id="email-panel">{t('admin.email.title')}</h2>
      {canResend ? (
        <button
          type="button"
          disabled={resend.isPending}
          onClick={() => {
            if (window.confirm(t(state === 'needs_check' ? 'admin.email.needsCheckConfirm' : 'admin.email.resendConfirm'))) resend.mutate();
          }}
        >
          {t('admin.email.resend')}
        </button>
      ) : (
        <p className={styles.muted}>{t('admin.email.none')}</p>
      )}
      {resend.error && (
        <p role="alert" className={styles.error}>
          {resend.error instanceof ApiError ? resend.error.message : String(resend.error)}
        </p>
      )}
    </section>
  );
}

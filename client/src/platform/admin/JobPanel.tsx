import { useMutation } from '@tanstack/react-query';
import { ApiError } from '../../api/http';
import { cancelJob, retryJob } from '../../api/job';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

/** 작업 큐: 다시 실행·취소 (P-12 §A.8). 할 수 있는 상태인지는 서버가 다시 검사한다. */
export function JobPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const state = String(rawValue(record.state) ?? '');
  // 예약 회차는 다음 회차가 이미 있으므로 예약 작업의 "지금 실행"을 쓴다
  const scheduled = String(rawValue(record.group_key) ?? '').startsWith('schedule:');
  const retry = useMutation({ mutationFn: () => retryJob(sysId), onSuccess: onChanged });
  const cancel = useMutation({ mutationFn: () => cancelJob(sysId), onSuccess: onChanged });
  const busy = retry.isPending || cancel.isPending;
  const error = retry.error ?? cancel.error;
  const canRetry = !scheduled && (state === 'failed' || state === 'needs_check');
  const canCancel = state === 'ready';

  return (
    <section className={styles.panel} aria-labelledby="job-panel">
      <h2 id="job-panel">{t('admin.job.title')}</h2>
      {!canRetry && !canCancel && <p className={styles.muted}>{t('admin.job.none')}</p>}
      <div className={styles.toolbar}>
        {canRetry && (
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (window.confirm(t(state === 'needs_check' ? 'admin.job.needsCheckConfirm' : 'admin.job.retryConfirm'))) retry.mutate();
            }}
          >
            {t('admin.job.retry')}
          </button>
        )}
        {canCancel && (
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (window.confirm(t('admin.job.cancelConfirm'))) cancel.mutate();
            }}
          >
            {t('admin.job.cancel')}
          </button>
        )}
      </div>
      {error && (
        <p role="alert" className={styles.error}>
          {error instanceof ApiError ? error.message : String(error)}
        </p>
      )}
    </section>
  );
}

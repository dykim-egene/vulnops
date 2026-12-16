import { useMutation } from '@tanstack/react-query';
import { useId } from 'react';
import { Link } from 'react-router';
import { ApiError } from '../../api/http';
import { recalculateSla } from '../../api/sla';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import styles from '../admin/admin.module.css';
import type { FormExtensionProps } from '../admin/formExtensions';

/** SLA 측정 기록: 대상 레코드로 이동, 현재 정의로 다시 계산 (P-16 §5). 할 수 있는 상태인지는 서버가 다시 검사한다 */
export function SlaRecordPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const heading = useId();
  const recalculate = useMutation({ mutationFn: () => recalculateSla(sysId), onSuccess: onChanged });
  const state = rawValue(record.state);
  const error = recalculate.error;

  return (
    <section className={styles.panel} aria-labelledby={heading}>
      <h2 id={heading}>{t('sla.record.title')}</h2>
      <div className={styles.toolbar}>
        <Link to={appPaths.record(String(rawValue(record.table_name)), String(rawValue(record.document)))}>{t('sla.record.open')}</Link>
        {(state === 'running' || state === 'paused') && (
          <button
            type="button"
            disabled={recalculate.isPending}
            onClick={() => {
              if (window.confirm(t('sla.record.confirm'))) recalculate.mutate();
            }}
          >
            {t('sla.record.recalculate')}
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

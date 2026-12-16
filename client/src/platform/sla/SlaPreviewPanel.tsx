import { useMutation } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import { previewSla } from '../../api/sla';
import { rawValue } from '../../api/table';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import adminStyles from '../admin/admin.module.css';
import type { FormExtensionProps } from '../admin/formExtensions';
import { DateInput } from '../fields/DateInput';
import styles from './sla.module.css';

const text = (v: unknown): string | null => (v === null || v === undefined || v === '' ? null : String(v));

/** SLA 정의 폼: 시작 시각을 넣어 기한과 기준점 시각을 확인한다 (P-16 §9). 날짜 필드 방식은 계산할 것이 없어 보이지 않는다 */
export function SlaPreviewPanel({ record }: FormExtensionProps) {
  const heading = useId();
  const startId = useId();
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const [start, setStart] = useState(() => new Date().toISOString());
  const preview = useMutation({
    mutationFn: () =>
      previewSla({
        start,
        duration_minutes: Number(rawValue(record.duration_minutes)),
        calendar: text(rawValue(record.calendar)),
        thresholds: text(rawValue(record.thresholds)),
      }),
  });
  if (rawValue(record.target_type) !== 'duration') return null;
  const valid = !Number.isNaN(Date.parse(start));

  return (
    <section className={adminStyles.panel} aria-labelledby={heading}>
      <h2 id={heading}>{t('sla.preview.title')}</h2>
      <p className={adminStyles.muted}>{t('sla.preview.help')}</p>
      <div className={adminStyles.toolbar}>
        <label htmlFor={startId}>{t('sla.preview.start')}</label>
        <span className={styles.start}>
          <DateInput
            kind="datetime"
            value={start}
            settings={dates}
            input={{ id: startId, 'aria-invalid': !valid || undefined }}
            onChange={setStart}
          />
        </span>
        <button type="button" disabled={!valid || preview.isPending} onClick={() => preview.mutate()}>
          {t('sla.preview.run')}
        </button>
      </div>
      {preview.error && (
        <p role="alert" className={adminStyles.error}>
          {preview.error instanceof ApiError ? preview.error.message : String(preview.error)}
        </p>
      )}
      {preview.data && (
        <div role="status">
          <table className={`${adminStyles.table} ${styles.preview}`}>
            <tbody>
              <tr>
                <th scope="row">{t('sla.preview.due')}</th>
                <td>{formatDateTime(preview.data.target_at, dates)}</td>
              </tr>
              {preview.data.points.map((p) => (
                <tr key={p.percent}>
                  <th scope="row">{t('sla.preview.point', { percent: p.percent })}</th>
                  <td>{formatDateTime(p.at, dates)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

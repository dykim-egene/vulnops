import { Link } from 'react-router';
import type { MyRequest } from '../../api/portal';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { portalPaths } from '../../shared/url';
import styles from './portal.module.css';

/** 내 요청 표: 번호, 요청 양식 제목, 상태, 만든 날, 마지막 변경일 (P-15 §B.4) */
export function RequestTable({ rows }: { rows: MyRequest[] }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  if (rows.length === 0) return <p className={styles.muted}>{t('portal.requests.none')}</p>;
  return (
    <table className={styles.table}>
      <thead>
        <tr>
          <th scope="col">{t('portal.requests.number')}</th>
          <th scope="col">{t('portal.requests.title')}</th>
          <th scope="col">{t('portal.requests.state')}</th>
          <th scope="col">{t('portal.requests.created')}</th>
          <th scope="col">{t('portal.requests.updated')}</th>
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={`${r.table}/${r.sys_id}`} className={r.closed ? styles.closed : undefined}>
            <td>
              <Link to={portalPaths.request(r.table, r.sys_id)}>{r.number || r.sys_id}</Link>
            </td>
            <td>{r.title}</td>
            <td>{r.state_display ?? r.state ?? ''}</td>
            <td>{formatDateTime(r.created_on, dates)}</td>
            <td>{formatDateTime(r.updated_on, dates)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

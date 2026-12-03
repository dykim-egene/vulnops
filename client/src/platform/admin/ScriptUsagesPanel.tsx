import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { rawValue } from '../../api/table';
import { fetchScriptUsages } from '../../api/script';
import { t } from '../../shared/i18n';
import { appPaths, isSysId, isTableName } from '../../shared/url';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

/** "이 Include를 사용하는 스크립트" — 문자열 검색 (P-08 §9.3) */
export function ScriptUsagesPanel({ record }: FormExtensionProps) {
  const apiName = String(rawValue(record.api_name) ?? '');
  const usages = useQuery({
    queryKey: ['script', 'usages', apiName],
    queryFn: () => fetchScriptUsages(apiName),
    enabled: apiName !== '',
  });
  return (
    <section className={styles.panel} aria-labelledby="usages-panel">
      <h2 id="usages-panel">{t('admin.usages.title')}</h2>
      <p className={styles.muted}>{t('admin.usages.note')}</p>
      {usages.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {usages.data && usages.data.usages.length === 0 && <p className={styles.muted}>{t('admin.usages.none')}</p>}
      {usages.data && usages.data.usages.length > 0 && (
        <ul>
          {usages.data.usages
            .filter((u) => isTableName(u.table) && isSysId(u.sys_id))
            .map((u) => (
              <li key={`${u.table}/${u.sys_id}`}>
                <Link to={appPaths.record(u.table, u.sys_id)}>{u.name || u.sys_id}</Link> <span className={styles.muted}>({u.table})</span>
              </li>
            ))}
        </ul>
      )}
      {usages.data?.truncated && <p className={styles.muted}>{t('admin.usages.truncated')}</p>}
    </section>
  );
}

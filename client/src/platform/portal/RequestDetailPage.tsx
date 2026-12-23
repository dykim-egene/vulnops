import { useMemo } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import type { RequestDetail } from '../../api/portal';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { isSysId, isTableName, portalPaths } from '../../shared/url';
import { FormSections } from '../form/FormSections';
import { fromRecord } from '../form/formState';
import { WorkflowProgressOnly } from '../workflow/WorkflowBar';
import { usePortalTitle } from './PortalLayout';
import { useRequestDetail } from './queries';
import styles from './portal.module.css';

const noop = () => undefined;

/** `/portal/requests/{table}/{sys_id}` — 내 요청 한 건 읽기 전용 보기 (P-15 §B.4). 스크립트·UI Policy는 실행하지 않는다 */
export function RequestDetailPage() {
  const { table, sysId } = useParams();
  const valid = isTableName(table) && isSysId(sysId);
  const detail = useRequestDetail(valid ? table : '', valid ? sysId : '');
  usePortalTitle(detail.data?.summary.number || t('portal.request'));
  if (!valid || detail.isError) {
    const notFound = !valid || (detail.error instanceof ApiError && detail.error.status === 404);
    return (
      <section>
        <p role="alert" className={styles.error}>
          {notFound ? t('portal.request.notFound') : t('portal.loadFailed')}
        </p>
        <Link to={portalPaths.requests()}>{t('portal.requests.back')}</Link>
      </section>
    );
  }
  if (!detail.data) return <p className={styles.muted}>{t('page.loading')}</p>;
  return <Detail detail={detail.data} />;
}

function Detail({ detail }: { detail: RequestDetail }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const { values, displays } = useMemo(() => fromRecord(detail.record), [detail.record]);
  const { summary, form } = detail;
  return (
    <section aria-labelledby="portal-request-title">
      <p>
        <Link to={portalPaths.requests()}>{t('portal.requests.back')}</Link>
      </p>
      <h1 id="portal-request-title">{summary.number ? `${summary.title} – ${summary.number}` : summary.title}</h1>
      {summary.state_display && (
        <p>
          {t('portal.requests.state')}: <strong>{summary.state_display}</strong>
        </p>
      )}
      {form.tabs.workflow && <WorkflowProgressOnly table={summary.table} sysId={summary.sys_id} />}
      <FormSections bundle={form} values={values} displays={displays} errors={{}} readOnlyForm dates={dates} onChange={noop} />
    </section>
  );
}

import { useSearchParams } from 'react-router';
import { MY_REQUESTS_PAGE, type RequestState } from '../../api/portal';
import { t } from '../../shared/i18n';
import { usePortalTitle } from './PortalLayout';
import { RequestTable } from './RequestTable';
import { useMyRequests } from './queries';
import styles from './portal.module.css';

const STATES: RequestState[] = ['', 'open', 'closed'];

const asState = (value: string | null): RequestState => (value === 'open' || value === 'closed' ? value : '');

/** `/portal/requests?state=open|closed&offset=` — 내 요청 전체 (P-15 §B.4) */
export function MyRequestsPage() {
  const [params, setParams] = useSearchParams();
  const state = asState(params.get('state'));
  const offset = Math.max(0, Number.parseInt(params.get('offset') ?? '0', 10) || 0);
  const page = useMyRequests(state, offset);
  const title = t('portal.requests');
  usePortalTitle(title);

  const go = (next: { state?: RequestState; offset?: number }) => {
    const search = new URLSearchParams();
    const s = next.state ?? state;
    const o = next.offset ?? 0;
    if (s) search.set('state', s);
    if (o > 0) search.set('offset', String(o));
    setParams(search);
  };
  const label = (s: RequestState) => (s === 'open' ? t('portal.requests.open') : s === 'closed' ? t('portal.requests.closed') : t('portal.requests.allStates'));
  const total = page.data?.total_count ?? 0;

  return (
    <section aria-labelledby="portal-requests">
      <h1 id="portal-requests">{title}</h1>
      <div className={styles.filters} role="group" aria-label={t('portal.requests.filter')}>
        {STATES.map((s) => (
          <button key={s || 'all'} type="button" aria-pressed={s === state} onClick={() => go({ state: s })}>
            {label(s)}
          </button>
        ))}
      </div>
      {page.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {page.isError && <p role="alert" className={styles.error}>{t('portal.loadFailed')}</p>}
      {page.data && (
        <>
          <RequestTable rows={page.data.rows} />
          {total > MY_REQUESTS_PAGE && (
            <nav className={styles.pager} aria-label={t('portal.requests.pages')}>
              <button type="button" disabled={offset === 0} onClick={() => go({ offset: Math.max(0, offset - MY_REQUESTS_PAGE) })}>
                {t('portal.requests.previous')}
              </button>
              <span>{t('portal.requests.range', { from: offset + 1, to: Math.min(total, offset + MY_REQUESTS_PAGE), total })}</span>
              <button type="button" disabled={offset + MY_REQUESTS_PAGE >= total} onClick={() => go({ offset: offset + MY_REQUESTS_PAGE })}>
                {t('portal.requests.next')}
              </button>
            </nav>
          )}
        </>
      )}
    </section>
  );
}

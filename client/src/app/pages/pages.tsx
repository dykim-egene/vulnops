import type { ReactNode } from 'react';
import { Navigate, useParams, useSearchParams } from 'react-router';
import { t } from '../../shared/i18n';
import { isSysId, isTableName, resolveHomePage } from '../../shared/url';
import { FormView } from '../../platform/form/FormView';
import { ListView } from '../../platform/list/ListView';
import { useCurrentUser, useHomePage } from '../shell/queries';
import { usePage } from '../shell/usePage';
import styles from './pages.module.css';

/** `/` → 홈 페이지 결정 규칙(P-09 §2.4)에 따라 이동. Role이 없는 사용자는 포털 (P-15 §B.3). */
export function HomeRedirect() {
  const me = useCurrentUser();
  const { data, isPending } = useHomePage();
  // 사용자를 못 읽으면 홈 페이지 조회가 꺼진 채 pending으로 남는다 → 기본 홈으로
  if (isPending && !me.isError) return <p className={styles.muted}>{t('page.loading')}</p>;
  return <Navigate to={resolveHomePage(data?.user_preference ?? null, data?.system_property ?? null, me.data?.roles ?? null)} replace />;
}

export function HomePage() {
  usePage(t('page.home'));
  return (
    <section className={styles.home}>
      <h1>{t('page.main')}</h1>
    </section>
  );
}

/** `/app/{table}/list?query=&view=` — 범용 리스트 (P-09 §7). */
export function ListPage() {
  const { table } = useParams();
  const [params] = useSearchParams();
  if (!isTableName(table)) return <NotFoundPage />;
  const view = params.get('view') ?? '';
  return <ListView key={`${table}/${view}`} table={table} view={view} query={params.get('query') ?? ''} />;
}

/** `/app/{table}/new?view=&query=`, `/app/{table}/{sysId}?view=` — 범용 폼 (P-08 §6). */
export function FormPage({ isNew = false }: { isNew?: boolean }) {
  const { table, sysId } = useParams();
  const [params] = useSearchParams();
  if (!isTableName(table) || (!isNew && !isSysId(sysId))) return <NotFoundPage />;
  const id = isNew ? null : (sysId ?? null);
  const view = params.get('view') ?? '';
  return <FormView key={`${table}/${id ?? 'new'}/${view}`} table={table} sysId={id} view={view} query={params.get('query')} />;
}

/** `/app/search?q=` — 전역 검색 결과 자리. */
export function SearchPage() {
  const [params] = useSearchParams();
  const q = params.get('q') ?? '';
  usePage(t('page.search'));
  return (
    <PageSection title={t('page.search')}>
      <p className={styles.muted}>{t('page.searchPending', { q })}</p>
    </PageSection>
  );
}

export function NotFoundPage() {
  usePage(t('page.notFound'), { record: false });
  return (
    <PageSection title={t('page.notFound')}>
      <p className={styles.muted}>{t('page.notFoundBody')}</p>
    </PageSection>
  );
}

function PageSection({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className={styles.placeholder}>
      <h1>{title}</h1>
      {children}
    </section>
  );
}

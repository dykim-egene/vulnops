import type { ReactNode } from 'react';
import { Navigate, useParams, useSearchParams } from 'react-router';
import { t } from '../../shared/i18n';
import { isSysId, isTableName, resolveHomePage } from '../../shared/url';
import { useHomePage } from '../shell/queries';
import { usePage } from '../shell/usePage';
import styles from './pages.module.css';

/** `/` → 홈 페이지 결정 규칙(P-09 §2.4)에 따라 이동. */
export function HomeRedirect() {
  const { data, isPending } = useHomePage();
  if (isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  return <Navigate to={resolveHomePage(data?.user_preference ?? null, data?.system_property ?? null)} replace />;
}

export function HomePage() {
  usePage(t('page.home'));
  return (
    <section className={styles.home}>
      <h1>{t('page.main')}</h1>
    </section>
  );
}

function Placeholder({ title, fields }: { title: string; fields: [string, string][] }) {
  return (
    <section className={styles.placeholder}>
      <h1>{title}</h1>
      <dl className={styles.fields}>
        {fields.map(([label, value]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{value || '—'}</dd>
          </div>
        ))}
      </dl>
      <p className={styles.muted}>{t('page.placeholder')}</p>
    </section>
  );
}

/** `/app/{table}/list` — 범용 리스트 자리 (M5). */
export function ListPage() {
  const { table } = useParams();
  const [params] = useSearchParams();
  if (!isTableName(table)) return <NotFoundPage />;
  return <ListPlaceholder table={table} query={params.get('query') ?? ''} view={params.get('view') ?? ''} />;
}

function ListPlaceholder({ table, query, view }: { table: string; query: string; view: string }) {
  const title = usePage(t('page.list', { table }));
  return (
    <Placeholder
      title={title}
      fields={[
        [t('page.field.table'), table],
        [t('page.field.query'), query],
        [t('page.field.view'), view],
      ]}
    />
  );
}

/** `/app/{table}/new`, `/app/{table}/{sysId}` — 범용 폼 자리 (P-08, M5). */
export function FormPage({ isNew = false }: { isNew?: boolean }) {
  const { table, sysId } = useParams();
  const [params] = useSearchParams();
  if (!isTableName(table) || (!isNew && !isSysId(sysId))) return <NotFoundPage />;
  return <FormPlaceholder table={table} sysId={isNew ? '' : (sysId ?? '')} view={params.get('view') ?? ''} />;
}

function FormPlaceholder({ table, sysId, view }: { table: string; sysId: string; view: string }) {
  const title = usePage(t(sysId ? 'page.form' : 'page.formNew', { table }));
  return (
    <Placeholder
      title={title}
      fields={[
        [t('page.field.table'), table],
        [t('page.field.sysId'), sysId],
        [t('page.field.view'), view],
      ]}
    />
  );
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

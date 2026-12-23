import { Link, useSearchParams } from 'react-router';
import { t } from '../../shared/i18n';
import { portalPaths } from '../../shared/url';
import { NO_CATEGORY } from './PortalHome';
import { usePortalTitle } from './PortalLayout';
import { usePortalForms, usePortalHome } from './queries';
import styles from './portal.module.css';

/** `/portal/forms?category={id}` — 분류별 요청 양식 목록 (P-15 §B.2). 분류 이름은 홈 응답에서 찾는다 */
export function FormListPage() {
  const [params] = useSearchParams();
  const category = params.get('category') ?? '';
  const forms = usePortalForms(category);
  const home = usePortalHome();
  const title =
    category === NO_CATEGORY
      ? t('portal.forms.other')
      : (home.data?.categories.find((c) => c.sys_id === category)?.title ?? t('portal.forms.all'));
  usePortalTitle(title);

  return (
    <section aria-labelledby="portal-forms">
      <p>
        <Link to={portalPaths.home()}>{t('portal.backHome')}</Link>
      </p>
      <h1 id="portal-forms">{title}</h1>
      {forms.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {forms.isError && <p role="alert" className={styles.error}>{t('portal.loadFailed')}</p>}
      {forms.data?.length === 0 && <p className={styles.muted}>{t('portal.forms.none')}</p>}
      {forms.data && forms.data.length > 0 && (
        <ul className={styles.cards}>
          {forms.data.map((f) => (
            <li key={f.form_id}>
              <Link to={portalPaths.form(f.form_id)} className={styles.card}>
                <strong>{f.title}</strong>
                {f.description && <span>{f.description}</span>}
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

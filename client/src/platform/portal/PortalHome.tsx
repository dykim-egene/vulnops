import { Link } from 'react-router';
import { useBranding } from '../../app/branding/useBranding';
import { t, useI18n } from '../../shared/i18n';
import { portalPaths, toSafeLink } from '../../shared/url';
import { usePortalTitle } from './PortalLayout';
import { RequestTable } from './RequestTable';
import { usePortalHome } from './queries';
import styles from './portal.module.css';

/** 분류 없는 양식의 목록 (`/portal/forms?category=none`) */
export const NO_CATEGORY = 'none';

/** `/portal` — 배너 → 바로가기 → 요청 양식 분류 → 내 요청 최근 5건 (P-15 §B.2) */
export function PortalHome() {
  usePortalTitle(t('portal.home'));
  const { language } = useI18n();
  const { branding } = useBranding(language);
  const home = usePortalHome();

  return (
    <>
      <section className={styles.banner} data-background={branding.background} aria-labelledby="portal-banner">
        <h1 id="portal-banner">{branding.title || t('portal.welcome')}</h1>
        {/* 안내 문구는 일반 텍스트로만 (HTML 해석 안 함, §A.2) */}
        {branding.message && (
          <p className={styles.bannerMessage} data-testid="portal-message">
            {branding.message}
          </p>
        )}
      </section>
      {home.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {home.isError && <p role="alert" className={styles.error}>{t('portal.loadFailed')}</p>}
      {home.data && (
        <>
          {home.data.links.length > 0 && (
            <section className={styles.section} aria-labelledby="portal-links">
              <h2 id="portal-links">{t('portal.links')}</h2>
              <ul className={styles.cards}>
                {home.data.links.map((link) => {
                  // 서버가 `/portal/…`·`/p/…`만 저장하지만 화면도 내부 경로만 링크한다
                  const safe = toSafeLink(link.url);
                  if (safe?.kind !== 'internal') return null;
                  return (
                    <li key={link.url}>
                      <Link to={safe.to} className={styles.card}>
                        <strong>{link.title}</strong>
                        {link.description && <span>{link.description}</span>}
                      </Link>
                    </li>
                  );
                })}
              </ul>
            </section>
          )}
          <section className={styles.section} aria-labelledby="portal-categories">
            <h2 id="portal-categories">{t('portal.categories')}</h2>
            {home.data.categories.length === 0 && home.data.uncategorized === 0 ? (
              <p className={styles.muted}>{t('portal.forms.none')}</p>
            ) : (
              <ul className={styles.cards}>
                {home.data.categories.map((c) => (
                  <li key={c.sys_id}>
                    <Link to={portalPaths.forms(c.sys_id)} className={styles.card}>
                      <strong>{c.title}</strong>
                      {c.description && <span>{c.description}</span>}
                      <span>{t('portal.forms.count', { n: c.form_count })}</span>
                    </Link>
                  </li>
                ))}
                {home.data.uncategorized > 0 && (
                  <li>
                    <Link to={portalPaths.forms(NO_CATEGORY)} className={styles.card}>
                      <strong>{t('portal.forms.other')}</strong>
                      <span>{t('portal.forms.count', { n: home.data.uncategorized })}</span>
                    </Link>
                  </li>
                )}
              </ul>
            )}
          </section>
          <section className={styles.section} aria-labelledby="portal-recent">
            <div className={styles.sectionHeader}>
              <h2 id="portal-recent">{t('portal.recent')}</h2>
              <Link to={portalPaths.requests()}>{t('portal.requests.all')}</Link>
            </div>
            <RequestTable rows={home.data.requests} />
          </section>
        </>
      )}
    </>
  );
}

/** 포털 안의 없는 경로 */
export function PortalNotFound() {
  usePortalTitle(t('page.notFound'));
  return (
    <section>
      <h1>{t('page.notFound')}</h1>
      <p className={styles.muted}>{t('page.notFoundBody')}</p>
      <Link to={portalPaths.home()}>{t('portal.backHome')}</Link>
    </section>
  );
}

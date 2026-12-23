import { useEffect, useState } from 'react';
import { Link, Outlet } from 'react-router';
import { useAuth } from '../../app/auth/AuthProvider';
import { brandingVars, useBranding, useShellAccent } from '../../app/branding/useBranding';
import { Dropdown } from '../../app/shell/Dropdown';
import { useCurrentUser } from '../../app/shell/queries';
import { t, useI18n } from '../../shared/i18n';
import { ReferenceOpenLinks } from '../fields/ReferenceField';
import { portalPaths } from '../../shared/url';
import styles from './portal.module.css';

export const PORTAL_MAIN_ID = 'portal-main';

/** 포털 화면의 탭 제목: `{화면 제목} | {브랜딩 제목 또는 고객 이름}` (P-15 §B.2) */
export function usePortalTitle(title: string): void {
  const { language } = useI18n();
  const brand = useBranding(language).branding.title;
  const tenant = useCurrentUser().data?.tenant;
  const site = brand || tenant || t('app.name');
  useEffect(() => {
    document.title = t('portal.pageTitle', { title, site });
  }, [title, site]);
}

function LanguagePicker() {
  const { language, languages } = useI18n();
  const { changeLanguage } = useAuth();
  const [busy, setBusy] = useState(false);
  if (languages.length < 2) return null;
  const change = async (value: string) => {
    setBusy(true);
    try {
      await changeLanguage(value);
    } catch {
      // 실패하면 지금 언어를 그대로 쓴다 (프로필 화면에서 다시 바꿀 수 있다)
    } finally {
      setBusy(false);
    }
  };
  return (
    <label className={styles.language}>
      <span className={styles.visuallyHidden}>{t('portal.language')}</span>
      <select value={language} disabled={busy} onChange={(e) => void change(e.target.value)}>
        {languages.map((l) => (
          <option key={l.id} value={l.id}>
            {l.native_name}
          </option>
        ))}
      </select>
    </label>
  );
}

function UserMenu() {
  const { data: user } = useCurrentUser();
  const { logout, endImpersonation } = useAuth();
  const name = user?.name ?? '';
  // 앱 셸 링크는 Role이 있는 사용자에게만 (UX일 뿐, 권한은 서버가 판단, §B.2)
  const hasRoles = (user?.roles.length ?? 0) > 0;
  return (
    <Dropdown label={t('topbar.user')} align="end" buttonClassName={styles.userButton} button={<span>{name}</span>}>
      {(close) => (
        <ul className={styles.menuList}>
          {hasRoles && (
            <li>
              <Link to="/app/home" className={styles.menuItem} onClick={close}>
                {t('portal.toApp')}
              </Link>
            </li>
          )}
          {user?.impersonator && (
            <li>
              <button
                type="button"
                className={styles.menuItem}
                onClick={() => {
                  close();
                  void endImpersonation();
                }}
              >
                {t('user.impersonate.end')}
              </button>
            </li>
          )}
          <li>
            <button type="button" className={styles.menuItem} onClick={() => void logout()}>
              {t('user.logout')}
            </button>
          </li>
        </ul>
      )}
    </Dropdown>
  );
}

/**
 * 포털 레이아웃 (P-15 §B.2): 상단 바(제목·내 요청·언어·사용자 메뉴), 본문, 아래 한 줄. 왼쪽 메뉴·탭·즐겨찾기 없음.
 * 브랜딩(§B.7)은 로그인 화면과 같은 공개 API를 사용자 언어로 받는다. 실패하면 기본 모양.
 */
export function PortalLayout() {
  const { language } = useI18n();
  const { branding } = useBranding(language);
  const { data: user } = useCurrentUser();
  useShellAccent();
  return (
    <div className={styles.portal} style={brandingVars(branding)}>
      <a href={`#${PORTAL_MAIN_ID}`} className={styles.skipLink}>
        {t('shell.skipToContent')}
      </a>
      <header className={styles.topbar}>
        <Link to={portalPaths.home()} className={styles.brand}>
          {branding.title || t('app.name')}
        </Link>
        <nav className={styles.nav} aria-label={t('portal.nav')}>
          <Link to={portalPaths.requests()}>{t('portal.requests')}</Link>
        </nav>
        <LanguagePicker />
        <UserMenu />
      </header>
      {user?.impersonator && (
        <p role="status" className={styles.impersonation}>
          {t('user.impersonate.banner', { user: user.user_name, by: user.impersonator })}
        </p>
      )}
      <main id={PORTAL_MAIN_ID} tabIndex={-1} className={styles.main}>
        <ReferenceOpenLinks.Provider value={false}>
          <Outlet />
        </ReferenceOpenLinks.Provider>
      </main>
      {branding.footer && (
        <footer className={styles.footer} data-testid="portal-footer">
          {branding.footer}
        </footer>
      )}
    </div>
  );
}

import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { t } from '../../shared/i18n';
import { HistoryIcon, MenuIcon, StarIcon } from '../../shared/icons';
import { HealthBadge } from '../HealthBadge';
import { Dropdown } from './Dropdown';
import { GlobalSearch } from './GlobalSearch';
import { useAuth } from '../auth/AuthProvider';
import { useShellBranding } from '../branding/useBranding';
import { PORTAL_HOME } from '../../shared/url';
import { useCurrentUser } from './queries';
import { NAVIGATOR_ID, useShell, type PageLink } from './ShellContext';
import { ShellLink } from './ShellLink';
import { ScopePicker, UpdateSetPicker } from './UpdateSetPicker';
import { ApprovalBadge } from './ApprovalBadge';
import styles from './TopBar.module.css';

function LinkList({ links, empty, onNavigate }: { links: PageLink[]; empty: string; onNavigate: () => void }) {
  if (links.length === 0) return <p className={styles.menuEmpty}>{empty}</p>;
  return (
    <ul className={styles.menuList}>
      {links.map((link) => (
        <li key={link.url}>
          <ShellLink url={link.url} className={styles.menuItem} onNavigate={onNavigate}>
            {link.title}
          </ShellLink>
        </li>
      ))}
    </ul>
  );
}

function initials(name: string): string {
  return name.trim().slice(0, 2).toUpperCase() || '?';
}

function ImpersonateForm({ onDone }: { onDone: () => void }) {
  const { impersonate } = useAuth();
  const [userName, setUserName] = useState('');
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!userName.trim()) return;
    setBusy(true);
    setFailed(false);
    try {
      await impersonate(userName.trim());
      onDone();
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };
  return (
    <form className={styles.menuForm} onSubmit={(e) => void submit(e)}>
      <label className={styles.menuMeta}>
        {t('user.impersonate.userName')}
        <input value={userName} onChange={(e) => setUserName(e.target.value)} autoFocus />
      </label>
      {failed && (
        <p role="alert" className={styles.menuError}>
          {t('user.impersonate.failed')}
        </p>
      )}
      <button type="submit" className={styles.menuItem} disabled={busy}>
        {t('user.impersonate.submit')}
      </button>
    </form>
  );
}

function UserMenu() {
  const { data: user } = useCurrentUser();
  const { logout, endImpersonation } = useAuth();
  const [impersonating, setImpersonating] = useState(false);
  const name = user?.name ?? '';
  const canImpersonate = !user?.impersonator && (user?.roles ?? []).includes('admin');
  return (
    <Dropdown
      label={t('topbar.user')}
      align="end"
      buttonClassName={styles.userButton}
      button={
        <>
          <span className={styles.avatar} aria-hidden="true">
            {initials(name)}
          </span>
          <span className={styles.userName}>{name}</span>
        </>
      }
    >
      {(close) => (
        <>
          <div className={styles.userCard}>
            <strong>{name}</strong>
            <span className={styles.menuMeta}>{user?.user_name}</span>
          </div>
          <ul className={styles.menuList}>
            <li>
              <Link to="/app/profile" className={styles.menuItem} onClick={close}>
                {t('user.profile')}
              </Link>
            </li>
            <li>
              <Link to="/app/my-notifications" className={styles.menuItem} onClick={close}>
                {t('user.notifications')}
              </Link>
            </li>
            <li>
              <Link to={PORTAL_HOME} className={styles.menuItem} onClick={close}>
                {t('user.portal')}
              </Link>
            </li>
            <li><button type="button" className={styles.menuItem} disabled>{t('user.preferences')}</button></li>
            {canImpersonate && (
              <li>
                {impersonating ? (
                  <ImpersonateForm
                    onDone={() => {
                      setImpersonating(false);
                      close();
                    }}
                  />
                ) : (
                  <button type="button" className={styles.menuItem} onClick={() => setImpersonating(true)}>
                    {t('user.impersonate')}
                  </button>
                )}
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
          <div className={styles.userFooter}>
            <HealthBadge />
          </div>
        </>
      )}
    </Dropdown>
  );
}

/** 가장 중 표시 (P-04 §8.3) */
function ImpersonationBanner() {
  const { data: user } = useCurrentUser();
  if (!user?.impersonator) return null;
  return (
    <p role="status" className={styles.impersonationBanner}>
      {t('user.impersonate.banner', { user: user.user_name, by: user.impersonator })}
    </p>
  );
}

export function TopBar() {
  const { navToggleRef, navOpen, toggleNav, favorites, history, openTab } = useShell();
  /** 고객 브랜딩 제목 (P-15 §A.3 Q3). 없으면 기본 이름 */
  const brandTitle = useShellBranding().title;
  return (
    <header className={styles.topbar}>
      <button
        ref={navToggleRef}
        type="button"
        className={styles.iconButton}
        aria-label={t('topbar.toggleNav')}
        title={t('topbar.toggleNav')}
        aria-expanded={navOpen}
        aria-controls={NAVIGATOR_ID}
        onClick={toggleNav}
      >
        <MenuIcon />
      </button>
      <Link to="/" className={styles.logo} aria-label={t('topbar.home')}>
        {brandTitle || t('app.name')}
      </Link>
      <Dropdown label={t('topbar.favorites')} buttonClassName={styles.iconButton} button={<StarIcon />}>
        {(close) => (
          <>
            <LinkList links={favorites} empty={t('favorites.empty')} onNavigate={close} />
            <button
              type="button"
              className={`${styles.menuItem} ${styles.menuAction}`}
              onClick={() => {
                close();
                openTab('favorites');
              }}
            >
              {t('favorites.manage')}
            </button>
          </>
        )}
      </Dropdown>
      <Dropdown label={t('topbar.history')} buttonClassName={styles.iconButton} button={<HistoryIcon />}>
        {(close) => <LinkList links={history} empty={t('history.empty')} onNavigate={close} />}
      </Dropdown>
      <div className={styles.spacer} />
      <ImpersonationBanner />
      <GlobalSearch />
      <ScopePicker />
      <UpdateSetPicker />
      <ApprovalBadge />
      <UserMenu />
    </header>
  );
}

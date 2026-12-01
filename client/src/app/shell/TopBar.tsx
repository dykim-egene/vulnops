import { Link } from 'react-router';
import { t } from '../../shared/i18n';
import { HistoryIcon, MenuIcon, StarIcon } from '../../shared/icons';
import { HealthBadge } from '../HealthBadge';
import { Dropdown } from './Dropdown';
import { GlobalSearch } from './GlobalSearch';
import { useAuth } from '../auth/AuthProvider';
import { useCurrentUser } from './queries';
import { NAVIGATOR_ID, useShell, type PageLink } from './ShellContext';
import { ShellLink } from './ShellLink';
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

function UserMenu() {
  const { data: user } = useCurrentUser();
  const { logout } = useAuth();
  const name = user?.name ?? '';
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
      {() => (
        <>
          <div className={styles.userCard}>
            <strong>{name}</strong>
            <span className={styles.menuMeta}>{user?.user_name}</span>
          </div>
          <ul className={styles.menuList}>
            {/* 프로필·설정은 M5, Impersonate는 M3 (P-04 §8) */}
            <li><button type="button" className={styles.menuItem} disabled>{t('user.profile')}</button></li>
            <li><button type="button" className={styles.menuItem} disabled>{t('user.preferences')}</button></li>
            <li><button type="button" className={styles.menuItem} disabled>{t('user.impersonate')}</button></li>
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

export function TopBar() {
  const { navToggleRef, navOpen, toggleNav, favorites, history, openTab } = useShell();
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
        {t('app.name')}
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
      <GlobalSearch />
      <UserMenu />
    </header>
  );
}

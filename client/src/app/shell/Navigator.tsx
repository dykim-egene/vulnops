import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { useLocation } from 'react-router';
import type { NavApplication, NavModule } from '../../api/navigation';
import { t, type MessageKey } from '../../shared/i18n';
import { ChevronDownIcon, ChevronRightIcon, PinIcon, StarFilledIcon, StarIcon } from '../../shared/icons';
import { filterApplications, visibleApplications } from './navigatorModel';
import { useNavigator } from './queries';
import { NAVIGATOR_ID, useShell, type NavTab, type PageLink } from './ShellContext';
import { Highlight, ShellLink } from './ShellLink';
import styles from './Navigator.module.css';

const TABS: { id: NavTab; label: MessageKey }[] = [
  { id: 'all', label: 'nav.tab.all' },
  { id: 'favorites', label: 'nav.tab.favorites' },
  { id: 'history', label: 'nav.tab.history' },
];

function FavoriteButton({ link }: { link: PageLink }) {
  const { isFavorite, toggleFavorite } = useShell();
  const active = isFavorite(link.url);
  const label = t(active ? 'favorites.remove' : 'favorites.add', { title: link.title });
  return (
    <button
      type="button"
      className={`${styles.star} ${active ? styles.starActive : ''}`}
      aria-label={label}
      title={label}
      aria-pressed={active}
      onClick={() => toggleFavorite(link)}
    >
      {active ? <StarFilledIcon size={14} /> : <StarIcon size={14} />}
    </button>
  );
}

interface TreeProps {
  apps: NavApplication[];
  query: string;
  currentUrl: string;
  onNavigate?: () => void;
}

function ModuleRow({ module, query, currentUrl, onNavigate }: { module: NavModule } & Omit<TreeProps, 'apps'>) {
  if (module.link_type === 'SEPARATOR' || !module.url) {
    return (
      <li className={styles.separator}>
        <span>{module.title}</span>
      </li>
    );
  }
  return (
    <li className={styles.moduleRow}>
      <ShellLink
        url={module.url}
        className={styles.moduleLink}
        title={module.hint ?? undefined}
        current={module.url === currentUrl}
        onNavigate={onNavigate}
      >
        <Highlight text={module.title} query={query} />
      </ShellLink>
      <FavoriteButton link={{ url: module.url, title: module.title }} />
    </li>
  );
}

function ApplicationTree({ apps, query, currentUrl, onNavigate }: TreeProps) {
  const { expanded, setExpanded } = useShell();
  const idPrefix = useId();
  if (apps.length === 0) return <p className={styles.empty}>{t('nav.noResults')}</p>;
  return (
    <ul className={styles.tree}>
      {apps.map((app) => {
        const containsCurrent = app.modules.some((m) => m.url === currentUrl);
        const isOpen = query.trim() ? true : (expanded[app.sys_id] ?? containsCurrent);
        const listId = `${idPrefix}-${app.sys_id}`;
        return (
          <li key={app.sys_id}>
            <button
              type="button"
              className={styles.appButton}
              aria-expanded={isOpen}
              aria-controls={listId}
              title={app.hint ?? undefined}
              onClick={() => setExpanded(app.sys_id, !isOpen)}
            >
              {isOpen ? <ChevronDownIcon size={14} /> : <ChevronRightIcon size={14} />}
              <span>
                <Highlight text={app.title} query={query} />
              </span>
            </button>
            {isOpen && (
              <ul id={listId} className={styles.modules}>
                {app.modules.map((module) => (
                  <ModuleRow
                    key={module.sys_id}
                    module={module}
                    query={query}
                    currentUrl={currentUrl}
                    onNavigate={onNavigate}
                  />
                ))}
              </ul>
            )}
          </li>
        );
      })}
    </ul>
  );
}

function PageLinkList({
  links,
  empty,
  currentUrl,
  favorite,
  onNavigate,
}: {
  links: PageLink[];
  empty: string;
  currentUrl: string;
  favorite?: boolean;
  onNavigate?: () => void;
}) {
  if (links.length === 0) return <p className={styles.empty}>{empty}</p>;
  return (
    <ul className={styles.modules}>
      {links.map((link) => (
        <li key={link.url} className={styles.moduleRow}>
          <ShellLink url={link.url} className={styles.moduleLink} current={link.url === currentUrl} onNavigate={onNavigate}>
            {link.title}
          </ShellLink>
          {favorite && <FavoriteButton link={link} />}
        </li>
      ))}
    </ul>
  );
}

/** 좌측 내비게이터 (P-09 §2.2). 고정(docked) 또는 오버레이로 렌더링된다. */
export function Navigator() {
  const shell = useShell();
  const { data, isPending, isError } = useNavigator();
  const location = useLocation();
  const [query, setQuery] = useState('');
  const filterRef = useRef<HTMLInputElement>(null);
  const tabRefs = useRef<Partial<Record<NavTab, HTMLButtonElement | null>>>({});
  const tabIdPrefix = useId();
  const currentUrl = location.pathname + location.search;
  const overlay = shell.mode === 'overlay';

  const apps = useMemo(() => visibleApplications(data?.applications ?? []), [data]);
  const filtered = useMemo(() => filterApplications(apps, query), [apps, query]);

  // 오버레이로 열리면 필터 입력으로 포커스를 옮긴다.
  useEffect(() => {
    if (overlay) filterRef.current?.focus();
  }, [overlay]);

  const onNavigate = overlay ? shell.closeOverlay : undefined;

  const onTabKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    const step = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    if (!step) return;
    event.preventDefault();
    const next = TABS[(index + step + TABS.length) % TABS.length];
    if (!next) return;
    shell.setTab(next.id);
    tabRefs.current[next.id]?.focus();
  };

  const showFilter = (value: string) => {
    setQuery(value);
    if (value && shell.tab !== 'all') shell.setTab('all');
  };

  const pinLabel = t(shell.pinned ? 'nav.unpin' : 'nav.pin');

  return (
    <nav id={NAVIGATOR_ID} aria-label={t('nav.label')} className={`${styles.navigator} ${overlay ? styles.overlay : ''}`}>
      <div className={styles.header}>
        <label htmlFor={`${tabIdPrefix}-filter`} className="visually-hidden">
          {t('nav.filter')}
        </label>
        <input
          id={`${tabIdPrefix}-filter`}
          ref={filterRef}
          type="search"
          className={styles.filter}
          placeholder={t('nav.filter')}
          autoComplete="off"
          value={query}
          onChange={(e) => showFilter(e.target.value)}
        />
        <button
          type="button"
          className={`${styles.pin} ${shell.pinned ? styles.pinActive : ''}`}
          aria-label={pinLabel}
          title={pinLabel}
          aria-pressed={shell.pinned}
          onClick={() => shell.setPinned(!shell.pinned)}
        >
          <PinIcon size={16} />
        </button>
      </div>

      <div role="tablist" aria-label={t('nav.tabs')} className={styles.tabs}>
        {TABS.map((tab, index) => {
          const selected = shell.tab === tab.id;
          return (
            <button
              key={tab.id}
              ref={(el) => {
                tabRefs.current[tab.id] = el;
              }}
              type="button"
              role="tab"
              id={`${tabIdPrefix}-tab-${tab.id}`}
              aria-selected={selected}
              aria-controls={`${tabIdPrefix}-panel`}
              tabIndex={selected ? 0 : -1}
              className={styles.tab}
              onClick={() => shell.setTab(tab.id)}
              onKeyDown={(e) => onTabKeyDown(e, index)}
            >
              {t(tab.label)}
            </button>
          );
        })}
      </div>

      <div
        role="tabpanel"
        id={`${tabIdPrefix}-panel`}
        aria-labelledby={`${tabIdPrefix}-tab-${shell.tab}`}
        className={styles.panel}
      >
        {shell.tab === 'all' &&
          (isPending ? (
            <p className={styles.empty}>{t('nav.loading')}</p>
          ) : isError ? (
            <p className={styles.empty} role="alert">
              {t('nav.error')}
            </p>
          ) : (
            <ApplicationTree apps={filtered} query={query} currentUrl={currentUrl} onNavigate={onNavigate} />
          ))}
        {shell.tab === 'favorites' && (
          <PageLinkList
            links={shell.favorites}
            empty={t('favorites.empty')}
            currentUrl={currentUrl}
            favorite
            onNavigate={onNavigate}
          />
        )}
        {shell.tab === 'history' && (
          <PageLinkList links={shell.history} empty={t('history.empty')} currentUrl={currentUrl} onNavigate={onNavigate} />
        )}
      </div>
    </nav>
  );
}

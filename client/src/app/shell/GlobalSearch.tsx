import { useEffect, useId, useMemo, useRef, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router';
import { t } from '../../shared/i18n';
import { SearchIcon } from '../../shared/icons';
import { appPaths } from '../../shared/url';
import { searchModules, visibleApplications } from './navigatorModel';
import { useNavigator } from './queries';
import { useShell } from './ShellContext';
import { Highlight, ShellLink } from './ShellLink';
import styles from './TopBar.module.css';

const HISTORY_MATCH_LIMIT = 5;

/** 상단 전역 검색 (P-09 §2.1). M1.5는 메뉴·히스토리 제목만 클라이언트에서 찾는다. */
export function GlobalSearch() {
  const [query, setQuery] = useState('');
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLFormElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const resultsId = useId();
  const navigate = useNavigate();
  const { data } = useNavigator();
  const { history } = useShell();

  const trimmed = query.trim();
  const modules = useMemo(
    () => searchModules(visibleApplications(data?.applications ?? []), trimmed),
    [data, trimmed],
  );
  const visits = useMemo(() => {
    const q = trimmed.toLocaleLowerCase();
    return q ? history.filter((h) => h.title.toLocaleLowerCase().includes(q)).slice(0, HISTORY_MATCH_LIMIT) : [];
  }, [history, trimmed]);
  const showResults = open && trimmed.length > 0;

  useEffect(() => {
    if (!showResults) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', onPointerDown);
    return () => document.removeEventListener('pointerdown', onPointerDown);
  }, [showResults]);

  const reset = () => {
    setQuery('');
    setOpen(false);
    inputRef.current?.blur();
  };

  const onSubmit = (event: FormEvent) => {
    event.preventDefault();
    if (!trimmed) return;
    navigate(appPaths.search(trimmed));
    reset();
  };

  return (
    <form role="search" className={styles.search} ref={rootRef} onSubmit={onSubmit}>
      <label htmlFor={`${resultsId}-input`} className="visually-hidden">
        {t('search.label')}
      </label>
      <SearchIcon className={styles.searchIcon} />
      <input
        id={`${resultsId}-input`}
        ref={inputRef}
        type="search"
        className={styles.searchInput}
        placeholder={t('search.placeholder')}
        autoComplete="off"
        value={query}
        aria-controls={resultsId}
        aria-expanded={showResults}
        onChange={(e) => {
          setQuery(e.target.value);
          setOpen(true);
        }}
        onFocus={() => setOpen(true)}
        onKeyDown={(e) => {
          if (e.key === 'Escape') setOpen(false);
        }}
      />
      {showResults && (
        <div id={resultsId} className={styles.searchResults} role="region" aria-label={t('search.label')}>
          {modules.length > 0 && (
            <>
              <div className={styles.menuHeading}>{t('search.modules')}</div>
              <ul className={styles.menuList}>
                {modules.map(({ module, application }) => (
                  <li key={module.sys_id}>
                    <ShellLink url={module.url} className={styles.menuItem} onNavigate={reset}>
                      <span>
                        <Highlight text={module.title} query={trimmed} />
                      </span>
                      <span className={styles.menuMeta}>{application.title}</span>
                    </ShellLink>
                  </li>
                ))}
              </ul>
            </>
          )}
          {visits.length > 0 && (
            <>
              <div className={styles.menuHeading}>{t('search.history')}</div>
              <ul className={styles.menuList}>
                {visits.map((visit) => (
                  <li key={visit.url}>
                    <ShellLink url={visit.url} className={styles.menuItem} onNavigate={reset}>
                      <Highlight text={visit.title} query={trimmed} />
                    </ShellLink>
                  </li>
                ))}
              </ul>
            </>
          )}
          <button type="submit" className={`${styles.menuItem} ${styles.menuAction}`}>
            {t('search.all', { q: trimmed })}
          </button>
        </div>
      )}
    </form>
  );
}
